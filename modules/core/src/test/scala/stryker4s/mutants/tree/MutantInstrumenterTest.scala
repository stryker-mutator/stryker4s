package stryker4s.mutants.tree

import cats.data.{NonEmptyList, NonEmptyVector}
import cats.syntax.option.*
import fs2.io.file.Path
import stryker4s.exception.UnableToBuildPatternMatchException
import stryker4s.extension.TreeExtensions.*
import stryker4s.model.*
import stryker4s.mutants.applymutants.ActiveMutationContext
import stryker4s.mutation.{ConditionalTrue, EmptyString, GreaterThan, Mutation, True}
import stryker4s.testkit.{LogMatchers, Stryker4sSuite}
import stryker4s.testutil.TestData

import java.io.File.separator
import scala.meta.*

class MutantInstrumenterTest extends Stryker4sSuite with TestData with LogMatchers {

  val path = Path("foo/bar.scala")

  test("instrumentFile should transform 2 mutations into a match statement with 2 mutated and 1 original") {
    // Arrange
    val source = """class Foo { def foo = x >= 15 }""".parseSource
    val originalStatement = source.find("x >= 15".parseTerm).value
    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(originalStatement) ->
        toMutations(originalStatement, GreaterThan, "x > 15".parseTerm, "x <= 15".parseTerm)
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.testRunner)

    // Act
    val mutatedSource = sut.instrumentFile(context, mutants).mutatedSource
    val result = mutatedSource.dfsCollectFirst { case t: Term.Match => t }.value

    // Assert
    assertEquals(result.expr, "_root_.stryker4s.activeMutation".parseTerm)
    assertEquals(
      result.casesBlock.cases,
      List(
        "case 0 => x > 15".parseCase,
        "case 1 => x <= 15".parseCase,
        """case _ => 
              _root_.stryker4s.coverage.coverMutant(0, 1)
              x >= 15""".parseCase
      )
    )
    val expected = """class Foo {
                  def foo = _root_.stryker4s.activeMutation match {
                    case 0 =>
                      x > 15
                    case 1 =>
                      x <= 15
                    case _ =>
                      _root_.stryker4s.coverage.coverMutant(0, 1)
                      x >= 15
                   }
                 }""".parseSource
    assertEquals(mutatedSource, expected)
    assertNotLoggedError("Failed to instrument mutants")
  }

  test("instrumentFile should place mutants on the correct statement even if the name appears twice") {
    val source = """class Foo {
        def foo = {
          val bar = true
          if (bar) 1 else 2
        }
      }""".parseSource
    val bars = source.collect { case f @ Term.Name("bar") => f }
    // bars should have length 2
    val originalStatement = bars.last

    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(originalStatement) -> toMutations(
        originalStatement,
        ConditionalTrue,
        Lit.Boolean(true),
        Lit.Boolean(false)
      )
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.testRunner)

    //   // Act
    val mutatedSource = sut.instrumentFile(context, mutants).mutatedSource
    val result = mutatedSource.dfsCollectFirst { case t: Term.Match => t }.value

    //   // Assert
    assertEquals(result.expr, "_root_.stryker4s.activeMutation".parseTerm)
    assertEquals(
      result.casesBlock.cases,
      List(
        "case 0 => true".parseCase,
        "case 1 => false".parseCase,
        """case _ =>
                _root_.stryker4s.coverage.coverMutant(0, 1)
                bar""".parseCase
      )
    )
    val expected = """class Foo {
        def foo = {
          val bar = true
          if (
            _root_.stryker4s.activeMutation match {
              case 0 =>
                true
              case 1 =>
                false
              case _ =>
                _root_.stryker4s.coverage.coverMutant(0, 1)
                bar
            }
          ) 1
          else 2
        }
      }""".parseSource
    assertEquals(mutatedSource, expected)
  }

  test("instrumentFile should only splice the outermost statement of nested mutations") {
    val source = """class Foo {
        def foo = if (cond) bar(true) else 15
      }""".parseSource
    val outerStatement = source.dfsCollectFirst { case t: Term.If => t }.value
    val innerStatement = source.find("bar(true)".parseTerm).value

    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(outerStatement) -> toMutations(
        outerStatement,
        ConditionalTrue,
        "if (true) bar(true) else 15".parseTerm
      ),
      PlaceableTree(innerStatement) -> toMutations(innerStatement, True, "bar(false)".parseTerm)
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.testRunner)

    // Act
    val result = sut.instrumentFile(context, mutants)

    // Assert
    assertEquals(
      result.splice.value.replacements.toNonEmptyList.toList.map(r => (r.begOffset, r.endOffset)),
      List((outerStatement.begOffset, outerStatement.endOffset))
    )
    // The spliced text contains both switches, just like rendering the whole tree does
    val splicedText = result.mutatedSourceText[fs2.Pure].compile.string
    assertNoDiff(splicedText.parseSource.structure, result.mutatedSource.structure)
  }

  test("instrumentFile should render spliced mutation switches with the dialect of the source") {
    implicit val dialect: Dialect = dialects.Scala3
    val source = """class Foo { def foo = if (x >= 15) bar(xs*) else 0 }""".parseSource
    val originalStatement = source.dfsCollectFirst { case t: Term.If => t }.value
    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(originalStatement) ->
        toMutations(originalStatement, GreaterThan, "if (x > 15) bar(xs*) else 0".parseTerm)
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.testRunner)

    val splicedText = sut.instrumentFile(context, mutants).mutatedSourceText[fs2.Pure].compile.string

    assert(splicedText.contains("bar(xs*)"), splicedText)
    assert(!splicedText.contains(": _*"), splicedText)
  }

  test("instrumentFile should lift a mutation switch on a field out of the initializer into a local method") {
    val source = """object Foo {
      val typed: Boolean = x >= 15
      var untyped = x >= 16
      lazy val lzy = x >= 17
      def method = x >= 18
    }""".parseSource
    val context = SourceContext(source, path)
    val mutants = List(15, 16, 17, 18).map { n =>
      val statement = source.find(s"x >= $n".parseTerm).value
      PlaceableTree(statement) -> toMutations(statement, GreaterThan, s"x > $n".parseTerm)
    }.toMap
    val sut = new MutantInstrumenter(InstrumenterOptions.sysContext(ActiveMutationContext.envVar))

    val result = sut.instrumentFile(context, mutants)

    val expected = """object Foo {
      val typed: Boolean = {
        def stryker4sMutationSwitch: Boolean = _root_.scala.sys.env.get("ACTIVE_MUTATION") match {
          case Some("0") => x > 15
          case _ => x >= 15
        }
        stryker4sMutationSwitch
      }
      var untyped = {
        def stryker4sMutationSwitch = _root_.scala.sys.env.get("ACTIVE_MUTATION") match {
          case Some("0") => x > 16
          case _ => x >= 16
        }
        stryker4sMutationSwitch
      }
      lazy val lzy = _root_.scala.sys.env.get("ACTIVE_MUTATION") match {
        case Some("0") => x > 17
        case _ => x >= 17
      }
      def method = _root_.scala.sys.env.get("ACTIVE_MUTATION") match {
        case Some("0") => x > 18
        case _ => x >= 18
      }
    }""".parseSource
    assertNoDiff(result.mutatedSource.structure, expected.structure)
    val splicedText = result.mutatedSourceText[fs2.Pure].compile.string
    assertNoDiff(splicedText.parseSource.structure, expected.structure)
  }

  test("instrumentFile should give each mutant of a large lifted mutation switch a method of its own") {
    // A data table: every mutant repeats all of it, so the switch is too large for one method
    def table(rows: Seq[String]) = rows.map(row => "\"" + row + "\"").mkString("Seq(", ", ", ")")
    val rows = (1 to 400).map(i => s"row $i")
    val source = s"object Foo { val all: Seq[String] = ${table(rows)} }".parseSource
    val originalStatement = source.find(table(rows).parseTerm).value
    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(originalStatement) ->
        toMutations(
          originalStatement,
          EmptyString,
          table("" +: rows.tail).parseTerm,
          table(rows.updated(1, "")).parseTerm
        )
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.sysContext(ActiveMutationContext.envVar))

    val result = sut.instrumentFile(context, mutants)

    val expected = s"""object Foo {
      val all: Seq[String] = {
        def stryker4sMutationSwitch: Seq[String] = _root_.scala.sys.env.get("ACTIVE_MUTATION") match {
          case Some("0") =>
            def stryker4sMutant: Seq[String] = ${table("" +: rows.tail)}
            stryker4sMutant
          case Some("1") =>
            def stryker4sMutant: Seq[String] = ${table(rows.updated(1, ""))}
            stryker4sMutant
          case _ => ${table(rows)}
        }
        stryker4sMutationSwitch
      }
    }""".parseSource
    assertNoDiff(result.mutatedSource.structure, expected.structure)
    val splicedText = result.mutatedSourceText[fs2.Pure].compile.string
    assertNoDiff(splicedText.parseSource.structure, expected.structure)
  }

  test("instrumentFile should lift a mutation switch on a statement of a class body out of the initializer") {
    val source = """class Foo { require(x >= 15) }""".parseSource
    val originalStatement = source.find("require(x >= 15)".parseTerm).value
    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(originalStatement) ->
        toMutations(originalStatement, GreaterThan, "require(x > 15)".parseTerm)
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.sysContext(ActiveMutationContext.envVar))

    val result = sut.instrumentFile(context, mutants).mutatedSource

    val expected = """class Foo {
      {
        def stryker4sMutationSwitch = _root_.scala.sys.env.get("ACTIVE_MUTATION") match {
          case Some("0") => require(x > 15)
          case _ => require(x >= 15)
        }
        stryker4sMutationSwitch
      }
    }""".parseSource
    assertNoDiff(result.structure, expected.structure)
  }

  test("instrumentFile should apply the correct instrumenter options") {
    val source = """class Foo { def foo = x >= 15 }""".parseSource
    val originalStatement = source.find("x >= 15".parseTerm).value
    val context = SourceContext(source, path)
    val mutants = Map(
      PlaceableTree(originalStatement) ->
        toMutations(originalStatement, GreaterThan, "x > 15".parseTerm, "x <= 15".parseTerm)
    )
    val sut = new MutantInstrumenter(InstrumenterOptions.sysContext(ActiveMutationContext.envVar))

    //   // Act
    val result = sut.instrumentFile(context, mutants).mutatedSource.dfsCollectFirst { case t: Term.Match => t }.value

    //   // Assert
    assertEquals(result.expr, "_root_.scala.sys.env.get(\"ACTIVE_MUTATION\")".parseTerm)
    assertEquals(
      result.casesBlock.cases,
      List(
        "case Some(\"0\") => x > 15".parseCase,
        "case Some(\"1\") => x <= 15".parseCase,
        "case _ => x >= 15".parseCase
      )
    )
  }

  test("instrumentFile should log failures correctly") {
    // Arrange
    val source = """class Foo { def foo = true }""".parse[Source].get
    val original = source.find(Lit.Boolean(true)).value
    val context = SourceContext(source, path)
    val mutants = Map(PlaceableTree(original) -> toMutations(original, True, Lit.Boolean(false), Lit.Boolean(true)))

    val sut = new MutantInstrumenter(InstrumenterOptions.testRunner) {
      override def buildMatch(cases: NonEmptyVector[Case]): Nothing =
        throw new Exception()
    }

    // Act
    val _ = interceptMessage[UnableToBuildPatternMatchException](
      s"""Failed to instrument mutants in `$path`.
         |Please open an issue on github and include the stacktrace and failed instrumentation code: https://github.com/stryker-mutator/stryker4s/issues/new""".stripMargin
    )(sut.instrumentFile(context, mutants))

    // Assert
    assertLoggedError(s"Failed to instrument mutants in `foo${separator}bar.scala`. Original statement: [true]")
    assertLoggedError("Failed mutation(s) '0, 1' at str(class Foo { def foo = true }):1:23")
    assertLoggedError("This is likely an issue on Stryker4s's end, please take a look at the debug logs")
  }

  test("instrumentFile should rethrow Stryker4sExceptions") {
    val source = """class Foo { def foo = true }""".parse[Source].get
    val original = source.find(Lit.Boolean(true)).value
    val context = SourceContext(source, path)
    val mutants = Map(PlaceableTree(original) -> toMutations(original, True, Lit.Boolean(false), Lit.Boolean(true)))

    val expectedException = UnableToBuildPatternMatchException(path)
    val sut = new MutantInstrumenter(InstrumenterOptions.testRunner) {
      override def defaultCase(placeableTree: PlaceableTree, mutantIds: NonEmptyList[MutantId]): Nothing =
        throw expectedException
    }

    // Act
    val result = intercept[UnableToBuildPatternMatchException](sut.instrumentFile(context, mutants))
    assertEquals(result, expectedException)
  }

  def toMutations[T <: Tree](
      original: Term,
      category: Mutation[T],
      firstReplacement: Term,
      replacements: Term*
  ): MutantsWithId = {
    NonEmptyVector
      .of(firstReplacement, replacements*)
      .zipWithIndex
      .map { case (replacement, id) =>
        MutantWithId(
          MutantId(id),
          MutatedCode(
            replacement,
            MutantMetadata(original.toString(), replacement.toString, category.mutationName, original.pos, none)
          )
        )
      }
  }
}
