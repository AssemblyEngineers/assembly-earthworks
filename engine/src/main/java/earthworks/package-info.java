/// Registers terrain design kinds and lowers the accepted terrain payload to guarded forms.
///
/// Lowering validates the frozen inputs and write footprint without reading captured ground. The
/// Engine replays the solve's recorded observations before planning. The forms carry block ID
/// guards, so the guards and exact observations serve different purposes.
///
/// A restoration writes the original state at a cell that the design no longer claims. A source
/// guard instead refines an existing authored operation at one verified former water source. Each
/// source guard must belong to exactly one operation and grants no additional write.
package earthworks;
