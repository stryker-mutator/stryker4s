package stryker4s.mutants.tree

import cats.data.Ior.Both
import cats.data.{Ior, NonEmptyList, NonEmptyVector}
import cats.syntax.all.*
import stryker4s.exception.{Stryker4sException, UnableToBuildPatternMatchException}
import stryker4s.extension.TreeExtensions.{treeEq, AncestorsExtension, TransformOnceExtension}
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

          val cases = mutableCases :+ default

          val mutationSwitch = Either
            .catchNonFatal(buildMatch(cases))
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

  /** Removes the given mutants from their mutation switches.
    *
    * A switch left with only its default case is replaced by the original statement: some code can not hold a `match`
    * at all (a macro that only accepts certain trees, like a query DSL), and fails again even with no mutant left in it
    */
  def removeMutants(mutantIds: Set[MutantId]): PartialFunction[Tree, Tree] = {
    // Match on mutation switching trees
    case tree: Term.Match if tree.expr === options.mutationContext =>
      val newCases =
        tree.casesBlock.cases.filterNot(caze => isMutated(caze) && mutantIds.contains(extractMutantId(caze.pat)))

      newCases match {
        case List(default) if !isMutated(default) => originalStatement(default)
        case _                                    => tree.copy(cases = newCases)
      }
  }

  /** The mutants each compile error is blamed on, and the errors that can not be blamed on any mutant.
    *
    * An error in a mutant's case is blamed on that mutant. An error elsewhere in a mutation switch, in its original
    * statement or on the switch itself (where a macro reports a tree it can not take), only happens because of the
    * switch, and is blamed on every mutant of the innermost switch that holds it.
    */
  def mutantIdsForCompileErrors(tree: Tree, errors: NonEmptyList[CompilerErrMsg]) = {
    val switches: List[Term.Match] = tree.collect {
      // Match on mutation switching trees
      case tree: Term.Match if tree.expr === options.mutationContext => tree
    }
    val mutationSwitchingCases: List[Case] = switches.flatMap(mutatedCases)

    // The mutants an error is blamed on, `true` when it is in the mutant's own case
    def blame(err: CompilerErrMsg): List[(MutantId, Boolean)] =
      mutationSwitchingCases.find(compileErrorIsIn(_, err)) match {
        case Some(caze) => List(extractMutantId(caze.pat) -> true)
        case None       =>
          switches
            .filter(compileErrorIsIn(_, err))
            .sortBy(switch => switch.endOffset - switch.begOffset)
            .headOption
            .toList
            .flatMap(mutatedCases)
            .map(caze => extractMutantId(caze.pat) -> false)
      }

    // A mutant's reason is an error in its own case when it has one
    def byMutant(blamed: List[List[(MutantId, Boolean, CompilerErrMsg)]]): Map[MutantId, CompilerErrMsg] =
      blamed.flatten.sortBy { case (_, ownCase, _) => ownCase }.map { case (id, _, err) => id -> err }.toMap

    errors
      .nonEmptyPartition(err =>
        blame(err) match {
          case Nil => err.asLeft
          case ids => ids.map { case (id, ownCase) => (id, ownCase, err) }.asRight
        }
      ) match {
      case Both(a, b)   => (a.some, byMutant(b.toList))
      case Ior.Left(a)  => (a.some, Map.empty[MutantId, CompilerErrMsg])
      case Ior.Right(b) => (none, byMutant(b.toList))
    }
  }

  private def mutatedCases(switch: Term.Match): List[Case] = switch.casesBlock.cases.filter(isMutated)

  // The default case holds the original statement
  private def isMutated(caze: Case): Boolean = caze.pat =!= Pat.Wildcard()

  /** The original statement in a switch's default case, without the coverage call in front of it
    */
  private def originalStatement(default: Case): Term = default.body match {
    case Term.Block(first :: stats) if isCoverageCall(first) =>
      stats match {
        case List(statement: Term) => statement
        case _                     => Term.Block(stats)
      }
    case body => body
  }

  private def isCoverageCall(stat: Stat): Boolean = stat match {
    case Term.Apply.After_4_6_0(fun, _) => fun.syntax == "_root_.stryker4s.coverage.coverMutant"
    case _                              => false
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

  /** Checks if the compile error is inside the tree (a mutant's case statement, or a mutation switch)
    */
  private def compileErrorIsIn(tree: Tree, error: CompilerErrMsg): Boolean = {
    error.offset match {
      case Some(offset) => tree.begOffset <= offset && tree.endOffset >= offset
      case None         => (tree.pos.startLine + 1) <= error.line && (tree.pos.lastLine + 1) >= error.line
    }
  }
}
