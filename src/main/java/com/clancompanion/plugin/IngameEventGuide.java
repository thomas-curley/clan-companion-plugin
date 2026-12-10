package com.clancompanion.plugin;

/**
 * Mutable state for an in-progress guided in-game event creation, one at a
 * time. Phase is advanced explicitly (never inferred backwards) -- either
 * automatically once ClanCompanionPlugin's GameTick handler confirms the next
 * phase's precondition live, or manually via the panel's Next button when
 * there's no reliable way to auto-detect it (e.g. nothing distinguishes
 * "Edit Mode is now on" from the outside).
 */
class IngameEventGuide
{
	enum Phase
	{
		/** Clan Home Events isn't open at all yet -- text instruction only, nothing on screen to highlight. */
		OPEN_PANEL,
		/** Events list is open; highlighting the Edit Mode button. */
		EDIT_MODE,
		/** Events list is open; highlighting the Create button. */
		CLICK_CREATE,
		/** The create form is open; walking field by field. */
		FIELDS,
		/** Every field's set; waiting for Create to be clicked in-game. */
		FINAL_CREATE
	}

	final IngameEvent event;
	Phase phase = Phase.OPEN_PANEL;
	/** Only meaningful while phase == FIELDS. */
	int fieldIndex;
	/**
	 * Snapshot of the Edit Mode / Create buttons' observable state, taken on
	 * the first tick spent in EDIT_MODE -- ClanCompanionPlugin auto-advances once
	 * it changes, which is the one reliable way to notice Edit Mode was
	 * toggled without knowing exactly how the game represents "enabled".
	 * Reset whenever the phase changes so a stale snapshot never carries over.
	 */
	String editModeSnapshot;

	IngameEventGuide(IngameEvent event)
	{
		this.event = event;
	}

	IngameEventGuideField currentField()
	{
		IngameEventGuideField[] fields = IngameEventGuideField.values();
		return fieldIndex < fields.length ? fields[fieldIndex] : null;
	}

	boolean isOnCreateStep()
	{
		return phase == Phase.FINAL_CREATE;
	}

	/** Moves to the next phase (or the next field, within FIELDS). */
	void advance()
	{
		editModeSnapshot = null;
		switch (phase)
		{
			case OPEN_PANEL:
				phase = Phase.EDIT_MODE;
				break;
			case EDIT_MODE:
				phase = Phase.CLICK_CREATE;
				break;
			case CLICK_CREATE:
				phase = Phase.FIELDS;
				break;
			case FIELDS:
				fieldIndex++;
				if (fieldIndex >= IngameEventGuideField.values().length)
				{
					phase = Phase.FINAL_CREATE;
				}
				break;
			case FINAL_CREATE:
				// Terminal -- completion is detected by the event appearing
				// in the live list, not advanced manually.
				break;
		}
	}

	/**
	 * Moves to the previous phase (or previous field, within FIELDS). Note:
	 * regressing out of EDIT_MODE/CLICK_CREATE/FIELDS while the underlying
	 * in-game panel the guide detected is still genuinely open will get
	 * immediately fast-forwarded again by ClanCompanionPlugin's live-state sync on
	 * the next tick -- that's a live, honest reflection of what's actually
	 * on screen, not a bug, but it does mean Back is really only "sticky"
	 * within FIELDS (moving between two already-open form fields), which is
	 * also the one place reviewing a previous step's target value actually
	 * matters.
	 */
	void regress()
	{
		editModeSnapshot = null;
		switch (phase)
		{
			case OPEN_PANEL:
				// Already at the start.
				break;
			case EDIT_MODE:
				phase = Phase.OPEN_PANEL;
				break;
			case CLICK_CREATE:
				phase = Phase.EDIT_MODE;
				break;
			case FIELDS:
				if (fieldIndex > 0)
				{
					fieldIndex--;
				}
				else
				{
					phase = Phase.CLICK_CREATE;
				}
				break;
			case FINAL_CREATE:
				phase = Phase.FIELDS;
				fieldIndex = IngameEventGuideField.values().length - 1;
				break;
		}
	}
}
