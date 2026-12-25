package stryker4s.run

import cats.data.Ior.Both
import cats.data.{Ior, NonEmptyList}
import cats.syntax.all.*
import fansi.Color
import fs2.Pure
import mutationtesting.MutantStatus
import stryker4s.config.Config
import stryker4s.log.Logger
import stryker4s.model.CompilerErrMsg.*
import stryker4s.model.{CompilerErrMsg, MutantResultsPerFile, MutatedFile}
import stryker4s.mutants.tree.MutantInstrumenter

import scala.meta.parsers.XtensionParseInputLike
import scala.meta.transversers.*
import scala.meta.{Dialect, Source}

trait RollbackHandler {
  def rollbackFiles(
      errors: NonEmptyList[CompilerErrMsg],
      allFiles: Vector[MutatedFile]
  ): Either[NonEmptyList[CompilerErrMsg], RollbackResult]
}

object RollbackHandler {

  def apply(instrumenter: MutantInstrumenter)(implicit log: Logger, config: Config) = new RollbackHandler {

    def rollbackFiles(
        errors: NonEmptyList[CompilerErrMsg],
        allFiles: Vector[MutatedFile]
    ): Either[NonEmptyList[CompilerErrMsg], RollbackResult] = {

      log.info(
        s"${Color.Red(errors.size.toString())} mutant(s) gave a compiler error. They will be marked as such in the report."
      )

      // Find all files that have a compile error
      val compileErrorFiles = allFiles.mapFilter { mutatedFile =>
        val errorsForFile = NonEmptyList.fromList(
          errors.filter(err => mutatedFile.fileOrigin.toString.endsWith(err.path))
        )
        errorsForFile.tupleLeft(mutatedFile)
      }
      // Go through filesWithErrors, parse the mutatedFile again and remove mutant case statement that have a compile error inside
      val filesWithRemovedErrors = compileErrorFiles
        .traverse { case (mutatedFile, errors) =>
          implicit val dialect: Dialect = config.scalaDialect
          val parsed =
            mutatedFile
              .mutatedSourceText[Pure]
              .compile
              .string
              .parse[Source]
              .get // Should always pass as we already parsed it once

          log.debug(
            s"Removing ${errors.size} mutants with compile errors from ${mutatedFile.fileOrigin}: ${errors
                .mkString_("'", "', '", "'")}"
          )
          val (errorsWithoutIds, compileErrorMutantIds) = instrumenter.mutantIdsForCompileErrors(parsed, errors)
          val treeWithoutErrors = parsed.transform(instrumenter.removeMutants(compileErrorMutantIds.keySet))

          // Split into mutants that have a compile error and mutants that don't
          val splitMutantsWithErrors = mutatedFile.mutants
            .nonEmptyPartition { mutant =>
              compileErrorMutantIds
                .get(mutant.id)
                .map(error => mutant.toMutantResult(MutantStatus.CompileError, statusReason = error.show.some))
                .toRight(mutant)
            }
            .map(mutatedFile.fileOrigin -> _.toList.toVector)

          splitMutantsWithErrors match {
            // Some mutants were removed, some still remain
            case Both(mutants, results) =>
              // If not all errors were removed, we can't continue (return a Left)
              errorsWithoutIds.toLeft(
                // Drop the splice info: it describes the pre-rollback tree, so the rewritten tree must be rendered whole
                mutatedFile
                  .copy(mutatedSource = treeWithoutErrors, mutants = mutants.toNev, splice = none)
                  .asRight -> results
              )
            // All mutants were removed
            case Ior.Right(results) => (mutatedFile.fileOrigin.asLeft, results).asRight
            // No mutants were removed. Something probably went wrong
            case Ior.Left(_) =>
              log.error(
                s"No mutants were removed in ${mutatedFile.fileOrigin} even though there were ${errors.size} compile errors."
              )
              errors.asLeft
          }
        }
        .map { files =>
          val ((pathsToFilterOut, fixedFiles), compileErrors) = files.unzip
            .bimap(_.partitionEither(identity), _.toMap)
          val allNewFiles =
            fixedFiles ++ allFiles
              .filterNot(f =>
                fixedFiles.exists(_.fileOrigin == f.fileOrigin) || pathsToFilterOut.contains(f.fileOrigin)
              )
          RollbackResult(allNewFiles, compileErrors)
        }

      filesWithRemovedErrors
    }
  }
}

final case class RollbackResult(newFiles: Seq[MutatedFile], compileErrors: MutantResultsPerFile)
