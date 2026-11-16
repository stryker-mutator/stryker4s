package stryker4s.mutants.tree

import cats.Monoid
import cats.syntax.all.*
import stryker4s.extension.TreeExtensions.*
import stryker4s.model.{IgnoredMutationReason, PlaceableTree}
import stryker4s.mutants.TreeTraverser
import stryker4s.mutants.findmutants.MutantMatcher

import scala.meta.Tree

class MutantCollector(traverser: TreeTraverser, matcher: MutantMatcher) {

  /** The tree the mutations of a node are placed on, or the tree they are reported on when they can not be placed
    */
  private type Placement = Either[(PlaceableTree, IgnoredMutationReason), PlaceableTree]

  def apply(tree: Tree): (Vector[IgnoredMutation], Map[PlaceableTree, Mutations]) = {

    // PartialFunction to check if the currently-visiting tree node is a node where we can place mutants
    val canPlaceF: PartialFunction[Tree, Placement] =
      Function
        .unlift(traverser.canPlace)
        .andThen(_.bimap({ case (t, reason) => PlaceableTree(t) -> reason }, PlaceableTree(_)))

    // PartialFunction that _sometimes_ matches and returns the mutations at a PlaceableTree `NonEmptyList[Mutant]`
    val onEnterF = matcher.allMatchers.andThen(f =>
      (placement: Placement) =>
        placement match {
          case Right(p) => p -> f(p)
          // Nothing can hold a mutation switch here, so report the mutations as ignored instead of dropping them
          case Left((p, reason)) => p -> f(p).fold(identity, _.tupleRight(reason)).asLeft[Mutations]
        }
    )

    // Walk through the tree and create a Map of PlaceableTree and Mutants
    val collected: Seq[(PlaceableTree, Either[IgnoredMutations, Mutations])] =
      tree.collectWithContext(canPlaceF)(onEnterF).reverse

    // IgnoredMutations are grouped by PlaceableTree, but we want all IgnoredMutations per file, which we can do with a combineAll
    Monoid.combineAll(
      collected.map {
        case (_, Left(m))  => (m.toVector, Map.empty[PlaceableTree, Mutations])
        case (p, Right(m)) => (Vector.empty, Map(p -> m))
      }
    )
  }
}
