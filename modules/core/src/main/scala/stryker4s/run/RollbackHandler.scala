package stryker4s.run

import cats.data.Ior.Both
import cats.data.{Ior, NonEmptyList}
import cats.syntax.all.*
import fansi.Color
import fs2.Pure
import mutationtesting.{MutantResult, MutantStatus}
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
      val rollbacks = compileErrorFiles
        .map { case (mutatedFile, errors) =>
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
          val treeWithoutErrors = parsed.transform(instrumenter.attemptRemoveMutant(errors))
          val (errorsWithoutIds, compileErrorMutantIds) = instrumenter.mutantIdsForCompileErrors(parsed, errors)

          // Split into mutants that have a compile error and mutants that don't
          val splitMutantsWithErrors = mutatedFile.mutants
            .nonEmptyPartition { mutant =>
              compileErrorMutantIds
                .get(mutant.id)
                .map(error => mutant.toMutantResult(MutantStatus.CompileError, statusReason = error.show.some))
                .toRight(mutant)
            }
            .map(_.toList.toVector)

          splitMutantsWithErrors match {
            // Some mutants were removed, some still remain
            case Both(mutants, results) =>
              // Drop the splice info: it describes the pre-rollback tree, so the rewritten tree must be rendered whole
              val fixedFile =
                mutatedFile.copy(mutatedSource = treeWithoutErrors, mutants = mutants.toNev, splice = none)
              FileRollback(mutatedFile, fixedFile.some, results, errorsWithoutIds)
            // All mutants were removed
            case Ior.Right(results) =>
              FileRollback(mutatedFile, none, results, errorsWithoutIds)
            // No mutants were removed
            case Ior.Left(_) => FileRollback(mutatedFile, mutatedFile.some, Vector.empty, errors.some)
          }
        }

      val unlinkedErrors = rollbacks.flatMap(_.unlinkedErrors.toList.flatMap(_.toList))
      NonEmptyList.fromList(unlinkedErrors.toList) match {
        // A compile error no mutant can be blamed for, and no mutant to remove: the code can not be fixed
        case Some(unlinked) if rollbacks.forall(_.results.isEmpty) =>
          rollbacks.foreach { rollback =>
            log.error(
              s"No mutants were removed in ${rollback.file.fileOrigin} even though there were ${rollback.unlinkedErrors
                  .foldMap(_.size)} compile errors."
            )
          }
          unlinked.asLeft
        case unlinked =>
          // A compiler can report errors in code that is correct once another error is gone (Scala 3 reports such
          // errors after looking for an import that would fix an earlier one), so compile again without the mutants
          // that were removed; an error that is still there with nothing left to blame stops the next round
          unlinked.foreach(errors =>
            log.warn(
              s"${errors.size} compile error(s) could not be linked to a mutant, compiling again without the " +
                s"${rollbacks.foldMap(_.results.size)} mutant(s) the other errors were: ${errors.mkString_("'", "', '", "'")}"
            )
          )
          val compileErrors: MutantResultsPerFile =
            rollbacks.filter(_.results.nonEmpty).map(rollback => rollback.file.fileOrigin -> rollback.results).toMap
          val rolledBackPaths = rollbacks.map(_.file.fileOrigin).toSet
          val allNewFiles =
            rollbacks.flatMap(_.rolledBack) ++ allFiles.filterNot(f => rolledBackPaths.contains(f.fileOrigin))
          RollbackResult(allNewFiles, compileErrors).asRight
      }
    }
  }
}

final case class RollbackResult(newFiles: Seq[MutatedFile], compileErrors: MutantResultsPerFile)

/** What rolling back one file's compile errors did: the file without the mutants that were removed (`None` when no
  * mutant is left in it), their results, and the errors no mutant could be blamed for.
  */
final private case class FileRollback(
    file: MutatedFile,
    rolledBack: Option[MutatedFile],
    results: Vector[MutantResult],
    unlinkedErrors: Option[NonEmptyList[CompilerErrMsg]]
)
