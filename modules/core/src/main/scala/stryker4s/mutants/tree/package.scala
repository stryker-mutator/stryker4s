package stryker4s.mutants

import cats.data.NonEmptyVector
import stryker4s.model.{IgnoredMutationReason, MutantWithId, MutatedCode, PlaceableTree}

import scala.meta.{Term, Tree}

package object tree {

  type Mutations = NonEmptyVector[MutatedCode]

  type IgnoredMutation = (MutatedCode, IgnoredMutationReason)
  type IgnoredMutations = NonEmptyVector[IgnoredMutation]

  type MutantsWithId = NonEmptyVector[MutantWithId]

  type MutationMatcher = PartialFunction[Tree, PlaceableTree => Mutations]

  /** The statement that marks a mutant as covered, from its id
    */
  type MutantCoverageTermFn = Int => Term

}
