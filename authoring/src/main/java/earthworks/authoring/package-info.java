/// Surveys captured ground and proposes terrain changes for review.
///
/// Other authoring components can publish [Formation] bytes as a solved data-file member named
/// `formation`. Earthworks reads the accepted member through `fits`. Use
/// [Formation#decode(java.nio.ByteBuffer)] when consuming a formation that may include openings.
///
/// A dependent's solver can check a line's corner radii with [CornerRadii], end a solve on a
/// located [Refusal] and read the site's Earthworks settings with
/// [SiteDefaults#read(org.assemblyengine.authoring.api.Problem)]. A structure that builds blocks
/// keeps the ground it covers in its own store with [GroundHistory]. [NaturalGround] tells it which
/// blocks the site counts as rock, soil or vegetation, [VanillaTraits] holds the block tables of
/// the game version that Earthworks knows and [VegetationClearing] takes the trees and plants from
/// the cells that a structure needs.
///
/// The saved ground binds to the accepted terrain payload by digest. Only tracked elevations
/// substitute their original states during a new survey. Other elevations use the current capture.
/// A pending restoration keeps its original and captured witness until an unclaimed cell is
/// observed at its exact original state.
///
/// The final support check runs over the captured world with the exact final replacements,
/// including restorations. A bare write can supply support when
/// [org.assemblyengine.authoring.api.Problem#defaultBlockState(String)] supplies an exact state.
/// Older targets are checked against their saved evidence and fixed legacy replay rules.
package earthworks.authoring;
