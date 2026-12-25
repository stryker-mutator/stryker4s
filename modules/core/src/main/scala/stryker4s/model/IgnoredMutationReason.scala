package stryker4s.model

/** Reason why a mutator did not produce a mutant
  */
sealed trait IgnoredMutationReason {
  def explanation: String
}

/** A mutation was excluded through user configuration
  */
case object MutationExcluded extends IgnoredMutationReason {
  def explanation: String = "Mutation was excluded by user configuration"
}

/** Weapon-regeX gave a failure when parsing a regular expression
  */
final case class RegexParseError(pattern: String, message: String) extends IgnoredMutationReason {
  def explanation: String =
    s"The Regex parser of weapon-regex couldn't parse this regex pattern: '$pattern'. Please report this issue at https://github.com/stryker-mutator/weapon-regex/issues. Inner error: $message"
}

final case class NoRegexMutationsFound(pattern: String) extends IgnoredMutationReason {
  def explanation: String = s"No mutations found in this regular expression: '$pattern'"
}

/** The statement is closed by an `end` marker, and there is no parent term to place the mutation switch on instead.
  * Replacing the statement itself would leave the marker misaligned.
  */
case object ClosedByEndMarker extends IgnoredMutationReason {
  def explanation: String =
    "This statement is closed by an `end` marker, so a mutation switch can not be placed on it"
}

/** The statement holding the mutation is so large that a mutation switch with all of its mutants would not fit in a JVM
  * method. Each mutant repeats the whole statement, so the mutants beyond what fits are left out.
  */
case object MutationSwitchTooLarge extends IgnoredMutationReason {
  def explanation: String =
    "The statement holding this mutation is too large to repeat once per mutant in a mutation switch within the JVM's 64 KB method limit"
}
