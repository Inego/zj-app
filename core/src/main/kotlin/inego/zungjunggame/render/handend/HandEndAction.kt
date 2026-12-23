package inego.zungjunggame.render.handend

/** Terminal hand-end button (under the center banner or score breakdown). */
enum class HandEndAction {
    /** Open the session score table. */
    ScoreTable,
    /** Deal the next hand within the current game. */
    NextHand,
    /** Open New Game setup (last hand of a finite game, or explicit restart). */
    NewGame,
    /** Start matchmaking again with the previous online queue settings. */
    PlayAgain,
    /** Leave a finished online table and return to Online home. */
    ReturnHome,
    /** Open the Shadow Ranked comparison tables for a finished challenge. */
    Comparison,
    /** Practice: undo the last player move. */
    PracticeUndo,
    /** Practice: restart the current deal from opening. */
    PracticeRestart,
    /** Practice: generate a fresh deal for the same target combo. */
    PracticeNewDeal,
    /** Practice: reopen Pattern Practice setup to change targets. */
    PracticeChangePatterns,
    /** Practice: leave Pattern Practice and return to the main menu. */
    PracticeExit,
}
