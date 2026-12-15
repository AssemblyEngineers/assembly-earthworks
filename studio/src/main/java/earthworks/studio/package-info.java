/// Contributes Earthworks drawing tools, solve review and terrain previews to Assembly Studio.
///
/// Preview readers use the accepted payload for the terrain result and the paired ground survey for
/// pre-grade input. The ground reader matches the payload digest across independent file versions.
/// An unavailable survey leaves its grade checks unavailable.
///
/// Review compares the locations of clears, placements and restorations separately from cut and
/// fill volumes. Source guards change how existing writes can proceed and add no locations of their
/// own. Studio's host manages review and acceptance, while Engine validates plans.
package earthworks.studio;
