package stryker4s.mutants

import cats.syntax.option.*
import munit.Location
import stryker4s.config.Config
import stryker4s.extension.TreeExtensions.*
import stryker4s.model.{ClosedByEndMarker, IgnoredMutationReason, MacroArgument}
import stryker4s.testkit.{LogMatchers, Stryker4sSuite}

import scala.meta.*

class TreeTraverserTest extends Stryker4sSuite with LogMatchers {

  implicit val config: Config = Config.default

  val traverser = new TreeTraverserImpl()

  test("can not place inside case guards") {
    val code = """x.bar(2) match {
        case 1 if x.foo() => 1
      }""".parseTerm

    val caseGuard = code.find("x.foo()".parseTerm).value
    assertCannotPlaceInside(caseGuard)
  }

  test("can place in case body") {
    val code = """x.bar(2) match {
        case 1 if x.foo() => 3
      }""".parseTerm
    assertCanPlaceOn(code.find(Lit.Int(3)).value)
  }

  test("can not place inside annotations") {
    val code = """
      @SuppressWarnings(Array("stryker4s.mutation.MethodExpression"))
      val x = foo()
        """.parseStat
    val annotation = code.dfsCollectFirst { case t: Mod.Annot => t }.value.init

    assertCannotPlaceInside(annotation)
  }

  test("can not place inside deep term Term") {
    val code = s"""def bar = P(CharIn("0-9").rep(1).!) map (_.toInt)""".parseDef
    assertCannotPlaceOn(code.find(Lit.String("0-9")).value)
  }

  test("can place outside part of a Term") {
    val code = """def bar = P(CharIn("0-9").rep(1).!) map (_.toInt)""".parseDef
    assertCanPlaceOn(code.find("P(CharIn(\"0-9\").rep(1).!) map (_.toInt)".parseTerm).value)
  }

  test("can not place on a for-yield that is closed by an end marker") {
    val code = parseScala3Source("""object Foo:
                                   |  def foo(xs: List[String]): List[String] =
                                   |    for
                                   |      x <- xs.filter(_ == "a")
                                   |    yield x
                                   |    end for
                                   |""".stripMargin)

    assertPlacesOnBlockAround(code.dfsCollectFirst { case t: Term.ForYield => t }.value)
  }

  test("can not place on a statement closed by an end marker halfway through a block") {
    val code = parseScala3Source("""object Foo:
                                   |  def foo(xs: List[String]): List[String] =
                                   |    if xs.isEmpty then println("empty")
                                   |    end if
                                   |    xs.filter(_ == "a")
                                   |""".stripMargin)

    // The end marker is stat 1 of 3, so only the statement directly before it is off-limits
    assertPlacesOnBlockAround(code.dfsCollectFirst { case t: Term.If => t }.value)
    assertCanPlaceOn(code.find("""xs.filter(_ == "a")""".parseTerm).value)
  }

  test("can not place on a statement in a template body that is closed by an end marker") {
    val code = parseScala3Source("""object Foo:
                                   |  if xs.isEmpty then println("empty")
                                   |  end if
                                   |  println("done")
                                   |""".stripMargin)

    // The if and the end marker are siblings in the template body, not in a Term.Block, so there is no parent to place
    // on either. The mutations in it are reported as ignored instead
    val ifTree = code.dfsCollectFirst { case t: Term.If => t }.value
    assertIgnoresOn(ifTree, ClosedByEndMarker)
    assertCannotPlaceOn(ifTree.parent.value)
    assertCanPlaceOn(code.find("""println("done")""".parseTerm).value)
  }

  test("can place in a method body that is closed by an end marker") {
    val code = parseScala3Source("""object Foo:
                                   |  def foo(xs: List[String]): List[String] =
                                   |    xs.filter(_ == "a")
                                   |  end foo
                                   |""".stripMargin)

    // `end foo` closes the definition, not the body, so it stays aligned when the body becomes a mutation switch
    assertCanPlaceOn(code.find("""xs.filter(_ == "a")""".parseTerm).value)
  }

  test("can not place in the arguments of a macro call, the mutations in them are ignored") {
    val code =
      parseScala3Source("""object Repo:
                          |  def adults(minAge: Int) = ctx.run(query[Person].filter(p => p.age >= lift(minAge)))
                          |  def named = quote {
                          |    people.filter(p => p.name == "Ann")
                          |  }
                          |  def renamed = querySchema[Person]("people", _.name -> "full_name")
                          |  def count(minAge: Int) = run(adults(minAge)).size > 0
                          |""".stripMargin)

    assertIgnoresOn(code.find("query[Person].filter(p => p.age >= lift(minAge))".parseTerm).value, MacroArgument("run"))
    // A function body is placed on anywhere else, but here the macro reads it as code
    assertCannotPlaceOn(code.find("p.age >= lift(minAge)".parseTerm).value)
    val quoted = code.dfsCollectFirst { case Term.Apply.After_4_6_0(Term.Name("quote"), args) =>
      args.values.head
    }.value
    assertIgnoresOn(quoted, MacroArgument("quote"))
    assertCannotPlaceOn(code.find("p.name == \"Ann\"".parseTerm).value)
    val renaming = code.dfsCollectFirst { case Term.Apply.After_4_6_0(_: Term.ApplyType, args) =>
      args.values.last
    }.value
    assertIgnoresOn(renaming, MacroArgument("querySchema"))
    // The macro calls themselves, and the code around them, are placed on as before
    assertCanPlaceOn(code.find("ctx.run(query[Person].filter(p => p.age >= lift(minAge)))".parseTerm).value)
    assertCanPlaceOn(code.dfsCollectFirst { case d: Defn.Def if d.name.value == "named" => d.body }.value)
    assertCanPlaceOn(code.find("run(adults(minAge)).size > 0".parseTerm).value)
  }

  test("can place in the arguments of a call that is not in macro-calls") {
    val code = parseScala3Source("""object Repo:
                                   |  def adults = quote(people.filter(p => p.age >= 18))
                                   |  def translated = ctx translate adults.filter(p => p.active)
                                   |""".stripMargin)
    val traverser = {
      // Shadows the suite's config
      implicit val config: Config = Config.default.copy(macroCalls = Seq("translate"))
      new TreeTraverserImpl()
    }

    val functionBody = code.find("p.age >= 18".parseTerm).value
    assertEquals(traverser.canPlace(functionBody).value.toOption.value, functionBody)
    val infixArgument = code.find("adults.filter(p => p.active)".parseTerm).value
    assertEquals(
      traverser.canPlace(infixArgument).value.leftValue,
      infixArgument -> (MacroArgument("translate"): IgnoredMutationReason)
    )
  }

  test("can not place inside type literals") {
    val code = "type Foo = \"Bar\" | \"Baz\"".parseStat
    assertCannotPlaceInside(code)
  }

  test("can place on a while body") {
    val code = "def foo = while (cond) xs.filter(_ == 1)".parseDef
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can place on a do-while body") {
    implicit val dialect: Dialect = dialects.Scala212
    val code = "def foo = do xs.filter(_ == 1) while (cond)".parseDef
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can place on a for body") {
    val code = "def foo = for (x <- xs) println(x)".parseDef
    assertCanPlaceOn(code.find("println(x)".parseTerm).value)
  }

  test("can place on the right-hand side of an assignment") {
    val code = "x = xs.filter(_ == 1)".parseTerm
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can not place on a named argument") {
    // An `inline` parameter can need a constant, so the switch goes on the enclosing statement, as for `f(true)`
    val code = "def foo = f(b = true)".parseDef
    assertCannotPlaceOn(code.find(Lit.Boolean(true)).value)
  }

  test("can not place on a named argument of a constructor") {
    val code = """class Foo extends Bar(x = "a")""".parseStat
    assertCannotPlaceOn(code.find(Lit.String("a")).value)
  }

  test("can place on a for-comprehension generator") {
    val code = "def foo = for { x <- xs.filter(_ == 1) } yield x".parseDef
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can place on a for-comprehension case generator") {
    implicit val dialect: Dialect = dialects.Scala3
    val code = "def foo = for { case (a, b) <- xs.filter(_ == 1) } yield a".parseDef
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can not place on the body of an extension group") {
    // An extension group may only contain methods, so its body can not become a mutation switch
    val code = parseScala3Source("""object Foo:
                                   |  extension (s: String)
                                   |    def a(sep: String = ",") = s + sep
                                   |    def b = s.isEmpty
                                   |""".stripMargin)
    assertCannotPlaceOn(code.dfsCollectFirst { case t: Defn.ExtensionGroup => t }.value.body)
  }

  test("can place on the right-hand side of a for-comprehension assignment") {
    val code = "def foo = for { x <- xs; y = x.filter(_ == 1) } yield y".parseDef
    assertCanPlaceOn(code.find("x.filter(_ == 1)".parseTerm).value)
  }

  test("can place on a context function body") {
    implicit val dialect: Dialect = dialects.Scala3
    val code = "(foo: Foo) ?=> xs.filter(_ == 1)".parseTerm
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can place on a given alias body") {
    implicit val dialect: Dialect = dialects.Scala3
    val code = "given foo: Foo = xs.filter(_ == 1)".parseStat
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can place on a statement of a secondary constructor body") {
    val code = """class Foo(a: Int) {
                 |  def this() = {
                 |    this(1)
                 |    xs.filter(_ == 1)
                 |  }
                 |}""".stripMargin.parseStat
    assertCanPlaceOn(code.find("xs.filter(_ == 1)".parseTerm).value)
  }

  test("can not place on the body of a polymorphic function literal") {
    implicit val dialect: Dialect = dialects.Scala3
    // The body has to be a function literal, so it can not be replaced by a mutation switch
    val code = "[T] => (x: T) => xs.filter(_ == 1)".parseTerm
    assertCannotPlaceOn(code.dfsCollectFirst { case t: Term.PolyFunction => t }.value.body)
  }

  test("can not place on a macro definition body") {
    implicit val dialect: Dialect = dialects.Scala213
    val code = "def foo: Int = macro fooImpl".parseStat
    assertCannotPlaceOn(code.dfsCollectFirst { case t: Defn.Macro => t }.value.body)
  }

  test("can not place on a named argument in a pattern") {
    implicit val dialect: Dialect = dialects.Scala3
    val code = """x match { case Foo(bar = "baz") => 1 }""".parseTerm
    assertCannotPlaceOn(code.dfsCollectFirst { case t: Pat.Assign => t }.value.rhs)
  }

  /** Asserts that the traverser places on the given tree itself
    */
  def assertCanPlaceOn(t: Term)(implicit loc: Location): Unit =
    assertEquals(traverser.canPlace(t).value.toOption.value, t)

  /** Asserts that the traverser does not place on the given tree itself, so it inherits the placement of its parents
    */
  def assertCannotPlaceOn(t: Tree)(implicit loc: Location): Unit =
    assertEquals(traverser.canPlace(t), none)

  /** Asserts that the traverser can neither place on the given tree nor on any of its parents, so mutations in it are
    * reported as ignored
    */
  def assertIgnoresOn(t: Term, reason: IgnoredMutationReason)(implicit loc: Location): Unit = {
    val (tree, actualReason) = traverser.canPlace(t).value.leftValue
    assertEquals(tree, t)
    assertEquals(actualReason, reason)
  }

  /** Asserts that traverser cannot place inside _any_ node of the given tree
    */
  def assertCannotPlaceInside(t: Tree)(implicit loc: Location): Unit =
    t.traverse { case t => assertCannotPlaceOn(t) }

  /** Asserts that the traverser cannot place on the given tree, but can place on the block around it, so that the
    * mutation switch wraps the `end` marker along with the statement it closes
    */
  def assertPlacesOnBlockAround(t: Tree)(implicit loc: Location): Unit = {
    assertCannotPlaceOn(t)
    t.parent.value match {
      case block: Term.Block => assertCanPlaceOn(block)
      case other             => fail(s"expected a Term.Block parent, got ${other.getClass.getSimpleName}")
    }
  }

  /** `end` markers only exist in the Scala 3 dialect, which is not the suite-wide default
    */
  def parseScala3Source(code: String)(implicit loc: Location): Source = {
    implicit val dialect: Dialect = dialects.Scala3
    code.parseSource
  }

}
