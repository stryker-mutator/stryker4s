package stryker4s.sbt

import cats.syntax.alternative.*
import cats.syntax.either.*
import sbt.{given, *}
import stryker4s.model.CompilerErrMsg

import java.io.File as JFile

object CompilerProblems {

  /** The errors among the problems a failed compile reported, split into errors on a source line (that can be linked to
    * a mutant and rolled back) and errors without a position (that can not).
    *
    * Warnings are left out. A failed compile reports every problem, warnings included, but a warning does not fail the
    * compile: fatal warnings are disabled for the mutated code. A warning on a line without a mutant (for example one
    * the original code already had, like an alphanumeric method used infix) would otherwise count as an error no mutant
    * can be blamed for, and stop the run.
    */
  def errors(
      problems: Seq[xsbti.Problem],
      relativePath: JFile => String
  ): (List[CompilerErrMsg], List[String]) =
    problems.toList
      .filter(_.severity() == xsbti.Severity.Error)
      .flatMap { problem =>
        val pos = problem.position()
        pos.sourceFile().asScala match {
          case Some(file) =>
            pos.line().asScala.map { line =>
              CompilerErrMsg(problem.message(), relativePath(file), line, pos.offset().asScala.map(_.toInt))
                .asLeft[String]
            }
          // Errors without a position can not be rolled back
          case None => Some(problem.message().asRight[CompilerErrMsg])
        }
      }
      .separate
}
