package stryker4s.exception

import cats.data.NonEmptyList
import cats.syntax.foldable.*
import fs2.io.file.Path
import stryker4s.model.CompilerErrMsg

import scala.util.control.NoStackTrace

sealed abstract class Stryker4sException(message: String) extends Exception(message)

final case class UnableToBuildPatternMatchException(file: Path)
    extends Stryker4sException(
      s"Failed to instrument mutants in `$file`.\nPlease open an issue on github and include the stacktrace and failed instrumentation code: https://github.com/stryker-mutator/stryker4s/issues/new"
    )

final case class InitialTestRunFailedException(message: String) extends Stryker4sException(message) with NoStackTrace

final case class TestSetupException(name: String)
    extends Stryker4sException(
      s"Could not setup mutation testing environment. Unable to resolve project $name. This could be due to compile errors or misconfiguration of Stryker4s. See debug logs for more information."
    )

final case class TestSetupFailedException(message: String) extends Stryker4sException(message)

final case class MutationRunFailedException(message: String) extends Stryker4sException(message)

/** The compiler failed with errors that have no source position, so they can not be linked to a mutant to roll back.
  */
final case class UnlinkedCompilerErrorsException(errs: NonEmptyList[String])
    extends Stryker4sException(
      "The mutated sources do not compile, and can not be recovered from. As a work-around, exclude the file from 'mutate' in your Stryker4s configuration. Compiler errors:\n"
        + errs.mkString_("\n")
    )
    with NoStackTrace

final case class UnableToFixCompilerErrorsException(errs: NonEmptyList[CompilerErrMsg])
    extends Stryker4sException(
      "Unable to remove non-compiling mutants in the mutated files. As a work-around you can exclude them in the stryker.conf. Please report this issue at https://github.com/stryker-mutator/stryker4s/issues\n"
        + errs
          .map(err => s"${err.path}: '${err.msg}'")
          .mkString_("\n")
    )
