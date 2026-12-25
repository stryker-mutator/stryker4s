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

/** The code is in the body of an `inline` definition, which is expanded at each call site. A mutation switch would be
  * expanded with it, where macros and inline matches that need the original code can not compile it.
  */
case object InlineDefinition extends IgnoredMutationReason {
  def explanation: String =
    "This code is in an `inline` definition, which is expanded at its call sites, so a mutation switch can not be placed in it"
}
