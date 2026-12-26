package stryker4s.mutants.tree

import cats.data.NonEmptyVector
import cats.syntax.either.*
import cats.syntax.option.*
import mutationtesting.{Location, Position}
import stryker4s.config.Config
import stryker4s.model.{
  ClosedByEndMarker,
  IgnoredMutationReason,
  MacroArgument,
  MutantMetadata,
  MutatedCode,
  PlaceableTree
}
import stryker4s.mutants.findmutants.{MutantMatcher, MutantMatcherImpl}
import stryker4s.mutants.{TreeTraverser, TreeTraverserImpl}
import stryker4s.testkit.{LogMatchers, Stryker4sSuite}

import java.util.concurrent.atomic.AtomicInteger
import scala.meta.*

class MutantCollectorTest extends Stryker4sSuite with LogMatchers {

  test("onEnter should only call 'isDefinedAt' on the PartialFunction once") {
    val onEnterCounter = new AtomicInteger(0)
    val matcher = new MutantMatcher {
      // if-guard is always true and counts how many times it is called
      override def allMatchers = {
        case _ if onEnterCounter.incrementAndGet() != -1 =>
          (_: PlaceableTree) =>
            NonEmptyVector
              .one(
                MutatedCode(
                  Term.Name("foo"),
                  MutantMetadata("<", ">", "GreaterThan", Location(Position(0, 7), Position(0, 8)), none)
                )
              )
              .asRight[IgnoredMutations]
      }
    }
    val sut = new MutantCollector(new TraverserStub(Term.Name("foo")), matcher)
    val tree = "def bar = 15 > 14".parseDef

    val (_, results) = sut(tree)
    val onEnterCalled = onEnterCounter.get()

    def lengthOfTree(t: Tree): Int = 1 + t.children.map(lengthOfTree(_)).sum
    assertEquals(onEnterCalled, lengthOfTree(tree))
    assert(onEnterCalled > 1)
    assertEquals(results.size, 1)
  }
  class TraverserStub(
      termToMatch: Term
  ) extends TreeTraverser {
    override def canPlace(currentTree: Tree): Option[Either[(Term, IgnoredMutationReason), Term]] =
      termToMatch.asRight.some
  }

  implicit val config: Config = Config.default

  test("apply should return the mutated code") {

    val sut = new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl())
    val tree = "def bar = 15 > 14".parseStat

    val (ignored, found) = sut(tree)
    assertEquals(ignored, Vector.empty)
    assertEquals(found.size, 1)
  }

  test("apply should ignore instead of drop mutations that have nowhere to place a mutation switch") {
    implicit val dialect: Dialect = dialects.Scala3
    // The `if` is a statement of the template body, closed by an `end` marker, so there is no term to place on
    val tree = """object Foo:
                 |  if xs.isEmpty then println("empty")
                 |  end if
                 |""".stripMargin.parse[Source].get

    val sut = new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl())

    val (ignored, found) = sut(tree)
    assertEquals(found, Map.empty[PlaceableTree, Mutations])
    assertEquals(ignored.map(_._2).distinct, Vector(ClosedByEndMarker: IgnoredMutationReason))
    assertSameElements(
      ignored.map(_._1.metadata.mutatorName),
      // `xs.isEmpty` -> `xs.nonEmpty`, `""` and the two conditional mutations of the `if`
      Vector("MethodExpression", "StringLiteral", "ConditionalExpression", "ConditionalExpression")
    )
  }

  test("apply should ignore the mutations in the arguments of a macro call and place the ones around it") {
    implicit val dialect: Dialect = dialects.Scala3
    // Quill's `run` translates its argument into SQL at compile time, so a switch in it would not compile
    val tree = """object Repo:
                 |  def adultNames = ctx.run(people.filter(p => p.age >= 18)).filter(_.nonEmpty)
                 |""".stripMargin.parse[Source].get

    val sut = new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl())

    val (ignored, found) = sut(tree)
    assertEquals(ignored.map(_._2).distinct, Vector(MacroArgument("run"): IgnoredMutationReason))
    assertSameElements(
      ignored.map(_._1.metadata.mutatorName),
      // `>=` -> `>`, `<`, `==` and `filter` -> `filterNot`, all in the quoted query
      Vector("EqualityOperator", "EqualityOperator", "EqualityOperator", "MethodExpression")
    )
    // The `filter` on the query's result runs outside the macro
    assertEquals(
      found.keys.map(_.tree.syntax).toList,
      List("ctx.run(people.filter(p => p.age >= 18)).filter(_.nonEmpty)")
    )
    assertSameElements(
      found.values.loneElement.map(_.mutatedStatement.syntax).toVector,
      Vector(
        "ctx.run(people.filter(p => p.age >= 18)).filterNot(_.nonEmpty)",
        "ctx.run(people.filter(p => p.age >= 18)).filter(_.isEmpty)"
      )
    )
  }

}
