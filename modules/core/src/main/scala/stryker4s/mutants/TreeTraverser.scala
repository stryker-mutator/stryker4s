package stryker4s.mutants

import cats.syntax.all.*
import stryker4s.extension.TreeExtensions.TreeIsInExtension
import stryker4s.model.{ClosedByEndMarker, IgnoredMutationReason, InlineDefinition}
import stryker4s.mutation.ParentIsTypeLiteral

import scala.annotation.tailrec
import scala.meta.*

trait TreeTraverser {

  /** If the currently visiting node is a node where mutations can be placed, that node is returned as a `Right`.
    *
    * If it is a node where mutations can never be placed, and neither can any of its parents, it is returned as a
    * `Left` with the reason why. Mutations found in it are then reported as ignored instead of being lost.
    *
    * Otherwise `None`, meaning the node inherits the placement of its parents.
    */
  def canPlace(currentTree: Tree): Option[Either[(Term, IgnoredMutationReason), Term]]

}

final class TreeTraverserImpl() extends TreeTraverser {

  def canPlace(currentTree: Tree): Option[Either[(Term, IgnoredMutationReason), Term]] = currentTree match {
    case term: Term if isInlineDefinitionBody(term) => (term -> (InlineDefinition: IgnoredMutationReason)).asLeft.some
    // Inherits the placement of the inline definition's body
    case term: Term if isInInlineDefinition(term)                             => none
    case term: Term if canPlaceIn(term.parentOrNoTree, term)                  => term.asRight.some
    case term: Term if isClosedByEndMarker(term) && !hasPlaceableParent(term) =>
      (term -> (ClosedByEndMarker: IgnoredMutationReason)).asLeft.some
    case _ => none
  }

  private def canPlaceIn(parent: Tree, currentTree: Term): Boolean =
    (parent match {
      case Tree.NoTree           => false
      case ParentIsTypeLiteral() => false
      case name: Name            => !name.isDefinition
      // A statement of a block-like node: `Term.Block`, `Template.Body`, `Ctor.Block`, ...
      case _: Tree.Block                      => !isClosedByEndMarker(currentTree)
      case t: Term.Assign                     => (t.rhs eq currentTree) && !t.parent.exists(_.is[Term.ArgClause])
      case t: Tree.WithBody if hasTermBody(t) => t.body eq currentTree
      case _                                  => false
    }) && !parent.isIn[Mod.Annot]

  /** Extra explicit check on `Tree.WithBody` to exclude extension groups, macros or a polymorphic functions
    */
  private def hasTermBody(t: Tree.WithBody): Boolean = t match {
    case _: Defn.Def | _: Defn.Val | _: Defn.Var | _: Defn.GivenAlias                    => true
    case _: Term.FunctionTerm | _: Term.ForClause | _: Term.While | _: Term.Do | _: Case => true
    case _: Enumerator.Val | _: Enumerator.Generator | _: Enumerator.CaseGenerator       => true
    case _                                                                               => false
  }

  /** An `inline` definition's body is expanded at each call site. A mutation switch in it would be expanded there too,
    * where a macro that only accepts certain trees (a quoted query, for example) is handed a `match` it can not handle,
    * and the compile errors are at the call sites, not in any mutant
    */
  private def isInlineDefinition(tree: Tree): Boolean = tree match {
    case d: Defn.Def        => d.mods.exists(_.is[Mod.Inline])
    case d: Defn.Val        => d.mods.exists(_.is[Mod.Inline])
    case d: Defn.GivenAlias => d.mods.exists(_.is[Mod.Inline])
    case _                  => false
  }

  private def isInlineDefinitionBody(term: Term): Boolean = term.parent match {
    case Some(parent: Tree.WithBody) => isInlineDefinition(parent) && (parent.body eq term)
    case _                           => false
  }

  @tailrec
  private def isInInlineDefinition(tree: Tree): Boolean = tree.parent match {
    case Some(parent) => isInlineDefinition(parent) || isInInlineDefinition(parent)
    case None         => false
  }

  /** Whether the statement is immediately followed by an `end` marker.
    *
    * Replacing it without the `end` statement leaves the marker misaligned, so the mutation switch has to be placed on
    * a parent that contains the marker as well
    */
  private def isClosedByEndMarker(stat: Term): Boolean = stat.parent match {
    case Some(parent: Tree.Block) => isFollowedByEndMarker(parent.stats, stat)
    case _                        => false
  }

  @tailrec
  private def isFollowedByEndMarker(stats: List[Tree], stat: Term): Boolean = stats match {
    case s :: (_: Term.EndMarker) :: _ if s eq stat => true
    case s :: _ if s eq stat                        => false
    case _ :: rest                                  => isFollowedByEndMarker(rest, stat)
    case Nil                                        => false
  }

  /** Whether any parent can hold the mutation switch instead. Not every block is a term (a `Template.Body` for example
    * is not), so a statement closed by an `end` marker does not always have a parent to fall back on
    */
  @tailrec
  private def hasPlaceableParent(tree: Tree): Boolean = tree.parent match {
    case Some(parent: Term) if canPlaceIn(parent.parentOrNoTree, parent) => true
    case Some(parent)                                                    => hasPlaceableParent(parent)
    case None                                                            => false
  }
}
