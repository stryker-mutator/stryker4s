package stryker4s.sbt

import stryker4s.model.CompilerErrMsg
import stryker4s.testkit.Stryker4sSuite

import java.io.File
import java.util.Optional

class CompilerProblemsTest extends Stryker4sSuite {

  private val file = new File("src/main/scala/Foo.scala")

  test("errors on a source line can be linked to a mutant") {
    val (linked, unlinked) =
      CompilerProblems.errors(Seq(problem(xsbti.Severity.Error, "type mismatch", Some(file))), _.getPath())

    assertEquals(linked, List(CompilerErrMsg("type mismatch", "src/main/scala/Foo.scala", 12, Some(345))))
    assertEquals(unlinked, Nil)
  }

  test("errors without a position can not be linked") {
    val (linked, unlinked) =
      CompilerProblems.errors(Seq(problem(xsbti.Severity.Error, "Method too large", None)), _.getPath())

    assertEquals(linked, Nil)
    assertEquals(unlinked, List("Method too large"))
  }

  test("warnings are not compile errors, with or without a position") {
    val warnings = Seq(
      problem(xsbti.Severity.Warn, "Alphanumeric method isAfter is not declared infix", Some(file)),
      problem(xsbti.Severity.Warn, "match may not be exhaustive", None),
      problem(xsbti.Severity.Info, "some info", Some(file))
    )

    val (linked, unlinked) =
      CompilerProblems.errors(warnings :+ problem(xsbti.Severity.Error, "type mismatch", Some(file)), _.getPath())

    assertEquals(linked.map(_.msg), List("type mismatch"))
    assertEquals(unlinked, Nil)
  }

  private def problem(level: xsbti.Severity, text: String, source: Option[File]): xsbti.Problem =
    new xsbti.Problem {
      override def category(): String = ""
      override def severity(): xsbti.Severity = level
      override def message(): String = text
      override def position(): xsbti.Position = new xsbti.Position {
        override def line(): Optional[Integer] = Optional.of(12)
        override def lineContent(): String = ""
        override def offset(): Optional[Integer] = Optional.of(345)
        override def pointer(): Optional[Integer] = Optional.empty()
        override def pointerSpace(): Optional[String] = Optional.empty()
        override def sourcePath(): Optional[String] = Optional.ofNullable(source.map(_.getPath()).orNull)
        override def sourceFile(): Optional[File] = Optional.ofNullable(source.orNull)
      }
    }
}
