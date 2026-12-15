/// Surveys captured ground and proposes terrain changes for review.
///
/// Other authoring components can publish [Formation] bytes as a solved data-file member named
/// `formation`. Earthworks reads the accepted member through `fits`. Use
/// [Formation#decode(java.nio.ByteBuffer)] when consuming a formation that may include openings.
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
