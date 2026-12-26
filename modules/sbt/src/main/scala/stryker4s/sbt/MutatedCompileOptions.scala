package stryker4s.sbt

object MutatedCompileOptions {

  /** The compiler options added to the compile of the mutated code.
    *
    * Scala 3 looks for imports that would fix a "not found" or "not a member" error before it reports it, and that
    * search leaves later code without implicit conversions it finds otherwise: with one such error in a mutant, correct
    * code elsewhere failed with "None of the overloaded alternatives" (`Document("counter" -> counter)` in a file
    * compiled after it, Scala 3.10.1). An error outside any mutation switch can not be rolled back, so the run stopped,
    * and one inside a switch had its mutants reported as compile errors though they compile. The suggestions only add
    * hints to error messages, which a mutant's compile error does not need.
    */
  def added(scalaVersion: String): Seq[String] =
    if (scalaVersion.startsWith("3.")) Seq("-Ximport-suggestion-timeout", "0") else Nil
}
