package stryker4s.mutants.tree

import cats.data.Ior.Both
import cats.data.{Ior, NonEmptyList, NonEmptyVector}
import cats.syntax.all.*
import stryker4s.exception.{Stryker4sException, UnableToBuildPatternMatchException}
import stryker4s.extension.TreeExtensions.{treeEq, AncestorsExtension, NodeCountExtension, TransformOnceExtension}
import stryker4s.log.Logger
import stryker4s.model.*
import stryker4s.model.SourceReplacement.*

import scala.collection.immutable.SortedSet
import scala.meta.*

/** Instrument (place) mutants in a tree
  *
  * @param options
  *   Options for instrumenting a mutation switch, such as on what the mutation should be activated (like
  *   `sys.env.get("ACTIVE_MUTATION")`).
  */
class MutantInstrumenter(options: InstrumenterOptions)(implicit log: Logger) {

  def instrumentFile(context: SourceContext, mutantMap: Map[PlaceableTree, MutantsWithId]): MutatedFile = {

    // Rendered mutation switches for each outermost mutated statement, used to splice the file together
    val spliceReplacements = SortedSet.newBuilder[SourceReplacement]

    // Statements that are not inside another mutated statement. Nested mutated statements are rendered as part of their
    // outermost statement's mutation switch, so splicing them in separately would duplicate (overlapping) source ranges
    val outermostTrees = mutantMap.keySet.filterNot(
      _.tree.existsAncestorUpTo(context.source)(ancestor => mutantMap.contains(PlaceableTree(ancestor)))
    )

    def instrumentWithMutants(
        mutantMap: Map[PlaceableTree, MutantsWithId]
    ): PartialFunction[Tree, Tree] = {

      Function.unlift { originalTree =>
        val p = PlaceableTree(originalTree)
        mutantMap.get(p).map { case mutations =>
          val mutableCases = mutations.map(mutantToCase)

          // Continue deeper into the tree (without the currently placed mutants)
          val withDefaultsTransformed =
            PlaceableTree(p.tree.transformOnce(instrumentWithMutants(mutantMap - p)))
          val default = defaultCase(withDefaultsTransformed, mutations.map(_.id).toNonEmptyList)

          val mutationSwitch = Either
            .catchNonFatal(liftOutOfInitializer(originalTree, mutableCases, default))
            .valueOr { e =>
              log.error(
                s"Failed to instrument mutants in `${context.path}`. Original statement: [${originalTree.text}]"
              )
              log.error(
                s"Failed mutation(s) '${mutations.map(_.id.value).mkString_(", ")}' at ${originalTree.pos.input}:${originalTree.pos.startLine + 1}:${originalTree.pos.startColumn + 1}."
              )
              log.error(
                "This is likely an issue on Stryker4s's end, please take a look at the debug logs",
                e
              )
              throw UnableToBuildPatternMatchException(context.path)
            }

          if (outermostTrees.contains(p))
            spliceReplacements += SourceReplacement(p.tree.begOffset, p.tree.endOffset, mutationSwitch)

          mutationSwitch
        }
      }
    }

    val newTree = Either.catchNonFatal(context.source.transformOnce(instrumentWithMutants(mutantMap))).valueOr {
      case e: Stryker4sException => throw e
      case e                     =>
        log.error(s"Failed to instrument mutants in `${context.path}`.", e)
        throw new UnableToBuildPatternMatchException(context.path)
    }

    val mutations: MutantsWithId = mutantMap.map(_._2).toVector.toNev.get.flatten
    val source = context.source
    val dialect = source.origin.dialectOpt.getOrElse(
      throw new IllegalArgumentException("SourceSplice requires a source with a dialect set")
    )
    val splice = spliceReplacements.result().toNes.map(SourceSplice(source.text, dialect, _))

    MutatedFile(context.path, newTree, mutations, splice)
  }

  def mutantToCase(mutant: MutantWithId): Case = {
    val newTree = mutant.mutatedCode.mutatedStatement

    Case(options.pattern(mutant.id.value), none, newTree)
  }

  def defaultCase(placeableTree: PlaceableTree, mutantIds: NonEmptyList[MutantId]): Case = {
    val term = placeableTree.tree.asInstanceOf[Term]
    Case(
      Pat.Wildcard(),
      None,
      options.coverageStatement.fold(term) { coverageFn =>
        val coverageTerm = coverageFn(mutantIds.map(_.value))
        // Create a block, or place it in the original
        term match {
          case t @ Term.Block(stats) => t.copyWithComments(coverageTerm :: stats)
          case term                  => Term.Block(List(coverageTerm, term))
        }
      }
    )
  }

  def buildMatch(cases: NonEmptyVector[Case]): Term.Match =
    Term.Match.After_4_4_5(options.mutationContext, cases.toList)

  /** A statement in the body of a class, trait, object or package, and the right-hand side of a field defined there,
    * runs in the initializer: one JVM method for the whole body. A mutation switch repeats its statement once for every
    * mutant, so a body with many mutated statements, like a list of endpoint definitions, can exceed the JVM's 64 KB
    * limit on the size of a method ("Method too large"). Such a switch is wrapped in a local method, which the compiler
    * lifts out into a method of its own, leaving a single call in the initializer:
    *
    * {{{
    * val x: T = { def stryker4sMutationSwitch: T = <mutation switch>; stryker4sMutationSwitch }
    * }}}
    *
    * One large statement, like a data table, can make that method too large on its own. When the switch holds more than
    * [[MutantInstrumenter.SplitSwitchAboveNodes]] nodes, each mutant's case is wrapped in a local method as well, so
    * every method holds one copy of the statement at most: the original initializer held that copy too.
    *
    * The local methods have the field's declared type, so the switch is typed against the same expected type as the
    * original right-hand side. Lazy vals are initialized in a method of their own and are left as they are.
    */
  private def liftOutOfInitializer(original: Tree, mutantCases: NonEmptyVector[Case], default: Case): Term =
    initializerStatementType(original).fold[Term](buildMatch(mutantCases :+ default)) { declaredType =>
      val switchSize = (mutantCases :+ default).foldMap(_.nodeCount)
      val cases =
        if (switchSize > MutantInstrumenter.SplitSwitchAboveNodes)
          mutantCases.map(caze => caze.copy(body = inLocalMethod("stryker4sMutant", declaredType, caze.body)))
        else mutantCases
      inLocalMethod("stryker4sMutationSwitch", declaredType, buildMatch(cases :+ default))
    }

  // { def <name>: <declaredType> = <body>; <name> }
  private def inLocalMethod(name: String, declaredType: Option[Type], body: Term): Term.Block = {
    val methodName = Term.Name(name)
    Term.Block(List(Defn.Def.After_4_7_3(Nil, methodName, Nil, declaredType, body), methodName))
  }

  /** The declared type of the field when `tree` runs in an initializer (`Some(None)` when it has none), or `None`
    */
  private def initializerStatementType(tree: Tree): Option[Option[Type]] = tree.parent match {
    case Some(_: Template.Body)                                                              => Some(None)
    case Some(v: Defn.Val) if (v.rhs eq tree) && !v.mods.exists(_.is[Mod.Lazy]) && inBody(v) => Some(v.decltpe)
    case Some(v: Defn.Var) if (v.body eq tree) && inBody(v)                                  => Some(v.decltpe)
    case _                                                                                   => None
  }

  private def inBody(definition: Tree): Boolean =
    definition.parent.exists(p => p.is[Template.Body] || p.is[Pkg.Body] || p.is[Source])

  /** Removes any mutants that are in the same range as a compile error
    */
  def attemptRemoveMutant(errors: NonEmptyList[CompilerErrMsg]): PartialFunction[Tree, Tree] = {
    // Match on mutation switching trees
    case tree: Term.Match if tree.expr === options.mutationContext =>
      // Filter out any cases that are in the same range as a compile error
      val newCases = tree.casesBlock.cases.filterNot(caze =>
        (caze.pat =!= Pat.Wildcard()) && errors.exists(compileErrorIsInCaseStatement(caze, _))
      )

      tree.copy(cases = newCases)
  }

  def mutantIdsForCompileErrors(tree: Tree, errors: NonEmptyList[CompilerErrMsg]) = {
    val mutationSwitchingCases: List[Case] = tree.collect {
      // Match on mutation switching trees
      case tree: Term.Match if tree.expr === options.mutationContext =>
        // Filter out default case as it's not mutated
        tree.casesBlock.cases.filterNot(_.pat === Pat.Wildcard())
    }.flatten

    errors
      .nonEmptyPartition(err =>
        mutationSwitchingCases
          .find(compileErrorIsInCaseStatement(_, err))
          .map(caze => extractMutantId(caze.pat) -> err)
          .toRight(err)
      ) match {
      case Both(a, b)   => (a.some, b.toList.toMap)
      case Ior.Left(a)  => (a.some, Map.empty[MutantId, CompilerErrMsg])
      case Ior.Right(b) => (none, b.toList.toMap)
    }
  }

  /** Extracts the mutant id from a case statement
    */
  private def extractMutantId(pat: Pat) = pat match {
    case Lit.Int(value) =>
      MutantId(value)
    case Member.Apply(Name("Some"), Pat.ArgClause(List(Lit.String(value)))) =>
      MutantId(value.toInt)
    case _ => throw new IllegalArgumentException(s"Could not extract mutant id from '${pat.text}'")
  }

  /** Checks if the compile error is inside the mutant case statement
    */
  private def compileErrorIsInCaseStatement(caze: Case, error: CompilerErrMsg): Boolean = {
    error.offset match {
      case Some(offset) => caze.begOffset <= offset && caze.endOffset >= offset
      case None         => (caze.pos.startLine + 1) <= error.line && (caze.pos.lastLine + 1) >= error.line
    }
  }
}

object MutantInstrumenter {

  /** The most tree nodes a mutation switch lifted out of an initializer holds before each of its mutants gets a method
    * of its own.
    *
    * Below it a switch stays under the JVM's 64 KB limit on a method unless its code takes more than 65 bytes a node.
    * The densest code measured (Scala 3.9.0, a `Seq` of 200 case class rows with two named arguments each and 14
    * default arguments filled in) took 10 to 12 bytes a node: 19.9 KB for one copy of 1600 to 2000 nodes.
    */
  val SplitSwitchAboveNodes = 1000
}
