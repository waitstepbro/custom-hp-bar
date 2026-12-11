package com.customhpbar;

import com.google.inject.Provides;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Hitsplat;
import net.runelite.api.HitsplatID;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Player;
import net.runelite.api.Prayer;
import net.runelite.api.Quest;
import net.runelite.api.QuestState;
import net.runelite.api.Renderable;
import net.runelite.api.ScriptID;
import net.runelite.api.Skill;
import net.runelite.api.SkullIcon;
import net.runelite.api.SpritePixels;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.events.AnimationChanged;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.NpcChanged;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.PlayerDespawned;
import net.runelite.api.events.ProjectileMoved;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.callback.RenderCallback;
import net.runelite.client.callback.RenderCallbackManager;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.input.KeyManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDependency;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.itemstats.ItemStatPlugin;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.HotkeyListener;
import net.runelite.client.util.Text;

import javax.inject.Inject;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@PluginDescriptor(
	name = "Custom HP Bar",
	description = "Draws a custom health bar overlay with HP numbers directly on the bar",
	tags = {"hp", "health", "bar", "overlay", "npc", "combat"}
)
// Lets ItemStatChangesService be @Inject-ed below for the food/prayer restore hover previews.
@PluginDependency(ItemStatPlugin.class)
@Slf4j
public class CustomHpBarPlugin extends Plugin
{
	/** OSRS game tick length, for converting the configurable persist duration to ticks. */
	private static final double MS_PER_TICK = 600.0;

	/** A trail with no fresh observation this recently snaps to current HP instead of animating. */
	private static final long TRAIL_STALE_MS = 2000;

	/** Ape Atoll monsters that turn tolerant for good once Monkey Madness II is complete. */
	private static final Set<Integer> MM2_TOLERANT_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.MM_WAREHOUSE_SPIDER, NpcID.MM_CUTSCENE_SPIDER, NpcID.MM_JUNGLE_SCORPION, NpcID.MM_JUNGLE_SPIDER,
		NpcID.MM_JUNGLE_SNAKE, NpcID.MM_MONKEY_ARCHER, NpcID.MM_RAVINE_ARCHER, NpcID.MM_POSTED_ARCHER,
		NpcID.MM2_MONKEY_ARCHER, NpcID.MM_RELIGIOUS_GUARD, NpcID.MM_RELIGIOUS_TRAPDOOR_GUARD,
		NpcID.MM2_TORTURED_GORILLA_LAB, NpcID.MM2_TORTURED_GORILLA_LAB_DEFEATED,
		NpcID.MM2_TORTURED_GORILLA_STRONGHOLD, NpcID.MM2_TORTURED_GORILLA_1, NpcID.MM2_TORTURED_GORILLA_2,
		NpcID.MM2_TORTURED_GORILLA_NONCOMBAT, NpcID.MM2_DEMON_GORILLA_1_MELEE, NpcID.MM2_DEMON_GORILLA_1_RANGED,
		NpcID.MM2_DEMON_GORILLA_1_MAGIC, NpcID.MM2_DEMON_GORILLA_2_MELEE, NpcID.MM2_DEMON_GORILLA_2_RANGED,
		NpcID.MM2_DEMON_GORILLA_2_MAGIC, NpcID.MM2_DEMON_GORILLA_NONCOMBAT
	));

	/** Hitsplat types that represent real HP damage, for precise HP tracking. */
	private static final Set<Integer> DAMAGE_HITSPLATS = new HashSet<>(Arrays.asList(
		HitsplatID.DAMAGE_ME, HitsplatID.DAMAGE_OTHER,
		HitsplatID.DAMAGE_ME_CYAN, HitsplatID.DAMAGE_OTHER_CYAN,
		HitsplatID.DAMAGE_ME_ORANGE, HitsplatID.DAMAGE_OTHER_ORANGE,
		HitsplatID.DAMAGE_ME_YELLOW, HitsplatID.DAMAGE_OTHER_YELLOW,
		HitsplatID.DAMAGE_ME_WHITE, HitsplatID.DAMAGE_OTHER_WHITE,
		HitsplatID.DAMAGE_MAX_ME, HitsplatID.DAMAGE_MAX_ME_CYAN,
		HitsplatID.DAMAGE_MAX_ME_ORANGE, HitsplatID.DAMAGE_MAX_ME_YELLOW, HitsplatID.DAMAGE_MAX_ME_WHITE,
		HitsplatID.DAMAGE_ME_POISE, HitsplatID.DAMAGE_OTHER_POISE, HitsplatID.DAMAGE_MAX_ME_POISE,
		HitsplatID.POISON, HitsplatID.VENOM, HitsplatID.BURN, HitsplatID.BLEED,
		HitsplatID.BLOCK_ME, HitsplatID.BLOCK_OTHER
	));

	/** Config group, and the marker key that stops the one-time dropdown migration re-running. */
	private static final String CONFIG_GROUP = "customhpbar";
	private static final String CONFIG_MIGRATION_KEY = "mergedItemsMigrated";

	/** Damage trail timings, eyeballed from screenshots rather than sampled - see CLAUDE.md. */
	private static final int DAMAGE_TRAIL_HOLD_MS = 400;
	private static final int DAMAGE_TRAIL_DRAIN_MS = 250;

	/** How long a dead NPC's bar takes to fade out. Read by the overlay's death-fade pass too. */
	static final int DEATH_FADE_DURATION_MS = 600;

	/** Another player's damage, which powers greyOutOtherPlayerDamage. Not BLOCK_OTHER - see CLAUDE.md. */
	static final Set<Integer> OTHER_PLAYER_DAMAGE_HITSPLATS = new HashSet<>(Arrays.asList(
		HitsplatID.DAMAGE_OTHER, HitsplatID.DAMAGE_OTHER_CYAN, HitsplatID.DAMAGE_OTHER_ORANGE,
		HitsplatID.DAMAGE_OTHER_YELLOW, HitsplatID.DAMAGE_OTHER_WHITE, HitsplatID.DAMAGE_OTHER_POISE
	));

	/** Ticks after a hit taken that an NPC attacking you is credited with it - 1 absorbs event ordering. */
	private static final int SELF_HIT_ATTRIBUTION_TICKS = 1;

	/** Hitsplat type -> the status effect it signals, and the source of truth for which are status-relevant. */
	private static final Map<Integer, StatusEffect> STATUS_HITSPLAT_EFFECTS = buildStatusHitsplatEffects();

	private static Map<Integer, StatusEffect> buildStatusHitsplatEffects()
	{
		Map<Integer, StatusEffect> effects = new HashMap<>();
		effects.put(HitsplatID.VENOM, StatusEffect.VENOM);
		effects.put(HitsplatID.POISON, StatusEffect.POISON);
		effects.put(HitsplatID.BURN, StatusEffect.BURN);
		effects.put(HitsplatID.BLEED, StatusEffect.BLEED);
		effects.put(HitsplatID.DISEASE, StatusEffect.DISEASE);
		effects.put(HitsplatID.CORRUPTION, StatusEffect.CORRUPTION);
		return effects;
	}

	/** Non-real Moons of Peril mechanic entities (scrapped ghosts, the Blue Moon tornado) - untracked. */
	private static final Set<Integer> HIDDEN_MECHANIC_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.PMOON_BLOOD_BOSS_INVIS, NpcID.PMOON_BLUE_BOSS_INVIS, NpcID.PMOON_ECLIPSE_BOSS_INVIS,
		NpcID.PMOON_BOSS_WINTER_STORM
	));

	/** Normalized names for the same "Enraged" entities, matched as a backup to the ID list above. */
	private static final Set<String> HIDDEN_MECHANIC_NPC_NAMES = new HashSet<>(Arrays.asList(
		"enraged blood moon", "enraged blue moon", "enraged eclipse moon"
	));

	/**
	 * NPCs whose native overheads carry bars or icons we don't redraw, so their native bundle is never
	 * suppressed - Nameplates' own exclusion list, plus Doom's other two forms.
	 */
	private static final Set<Integer> NATIVE_OVERHEAD_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.ENT_TOTEMS_SITE_ICON, NpcID.GATHERING_EVENT_SAPLING_NPC_HPBAR_1X1,
		NpcID.GATHERING_EVENT_SAPLING_NPC_HPBAR_2X2, NpcID.YAMA_VOIDFLARE, NpcID.RAIDS_ICEDEMON_NONCOMBAT,
		14707, 14708, 14709
	));

	/** NPC IDs with no drop table of their own - never greyed out, since there's no loot to taint. */
	private static final Set<Integer> LOOTLESS_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.PMOON_BOSS_JAGUAR,
		// COMMUNAL_LOOT_NAMES matches "yama" by name, which exempts him and none of his minions.
		NpcID.YAMA_VOIDFLARE, NpcID.YAMA_JUDGE_OF_YAMA, NpcID.YAMA_IMP, NpcID.YAMA_METEOR_NPC
	));

	/** The trailing parenthetical the boss HP HUD appends to some names - the HUD's annotation, not the name. */
	private static final Pattern HUD_NAME_SUFFIX = Pattern.compile("\\s*\\([^()]*\\)$");

	/** Precompiled for normalizeNpcName, which runs for every NPC in the scene every frame. */
	private static final Pattern NAME_SEPARATORS = Pattern.compile("[:;]");
	private static final Pattern NAME_WHITESPACE = Pattern.compile("\\s+");

	/** Normalizes tags, non-breaking spaces, colons and whitespace so name comparisons are reliable. */
	private static String normalizeNpcName(String name)
	{
		if (name == null)
		{
			return null;
		}
		String separated = NAME_SEPARATORS.matcher(Text.standardize(name)).replaceAll(" ").trim();
		return NAME_WHITESPACE.matcher(separated).replaceAll(" ");
	}

	/**
	 * The crashed star, which is a nameless NPC riding the mineable object. Its health ratio is the
	 * current layer's remaining share on a scale of 50, not hitpoints - see CLAUDE.md.
	 */
	private static final int SHOOTING_STAR_NPC_ID = 10629;

	/** Doom of Mokhaiotl's three combat-form NPC IDs (no gameval constants exist for these). */
	private static final Set<Integer> DOOM_NPC_IDS = new HashSet<>(Arrays.asList(14707, 14708, 14709));

	/**
	 * Forms whose bar is a shield rather than hitpoints. Doom's value has to be derived; Kephri's is
	 * already the pool the HUD and npc_hp.csv report for that form, so only its colour changes.
	 */
	private static final Set<Integer> SHIELDED_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.DOM_BOSS_SHIELDED, NpcID.TOA_KEPHRI_BOSS_SHIELDED, NpcID.TOA_KEPHRI_BOSS_WEAK));

	/** Doom's shield pool: a flat 500 at every delve, unlike his own HP. See CLAUDE.md. */
	static final int DOOM_SHIELD_HP = 500;

	/**
	 * Doom's charge. The native bar goes up on the 12408 wind-up, one tick before the spotanim appears, and
	 * completes a tick after the beam animation starts - hence 14, not the 12 the beam itself takes. 3412
	 * rides the standing and shielded forms, 3414 the burrowed one.
	 */
	private static final Set<Integer> DOOM_CHARGE_SPOTANIMS = new HashSet<>(Arrays.asList(3412, 3414));
	private static final int DOOM_CHARGE_WINDUP_ANIM = 12408;

	/**
	 * Forms whose native bar is a charge or shield pool, not hitpoints - it reads a constant full there.
	 * Doom charges through both, so a swap into one carries the wind-up rather than ending it, and their
	 * ratio must never reach precise HP. Damage still lands on his real HP while burrowed, unlike shielded.
	 */
	private static final Set<Integer> DOOM_ALT_BAR_FORMS = new HashSet<>(Arrays.asList(
		NpcID.DOM_BOSS_SHIELDED, NpcID.DOM_BOSS_BURROWED));

	private static final int DOOM_CHARGE_INTERRUPT_ANIM = 12410;
	private static final int DOOM_CHARGE_TICKS = 14;

	/** Ticks a window survives without the spotanim before being dropped - it trails the wind-up by one. */
	private static final int DOOM_CHARGE_GRACE_TICKS = 2;

	/**
	 * A void flare charges from the tick it spawns until it detonates 26 ticks later, on animation 12136.
	 * Nothing marks the fill - no wind-up, no spotanim - and the bar is on a head bar getHealthRatio()
	 * cannot reach, so the spawn is the only anchor.
	 */
	private static final int YAMA_FLARE_CHARGE_TICKS = 26;

	/** A flare spawned in Yama's last phase starts at half health - nothing it reports says so. */
	private static final int YAMA_FLARE_LATE_HP = 71;
	private static final int YAMA_FINAL_PHASE_TRANSITIONS = 2;

	/** Backstop only: the settle window normally ends the moment a real ratio comes back, not on this. */
	private static final int SHIELD_SETTLE_TICKS = 15;

	/** Vasa's two combat-form IDs; max HP depends on the Challenge Mode varbit, not a static table. */
	private static final Set<Integer> VASA_NPC_IDS = new HashSet<>(Arrays.asList(7566, 7567));
	private static final int VASA_NORMAL_HP = 300;
	private static final int VASA_CM_HP = 450;

	/** ToA's five boss encounters' combat forms - the only ToA NPCs allowed to read the native boss HUD. */
	private static final Set<Integer> TOA_BOSS_NPC_IDS = new HashSet<>(Arrays.asList(
		// Akkha
		NpcID.AKKHA_SPAWN, NpcID.AKKHA_MELEE, NpcID.AKKHA_RANGE, NpcID.AKKHA_MAGE,
		NpcID.AKKHA_ENRAGE_SPAWN, NpcID.AKKHA_ENRAGE_INITIAL, NpcID.AKKHA_ENRAGE, NpcID.AKKHA_ENRAGE_DUMMY,
		NpcID.AKKHA_HEADBAR_NPC,
		// Zebak
		NpcID.TOA_ZEBAK, NpcID.TOA_ZEBAK_ENRAGED, NpcID.TOA_ZEBAK_DEAD,
		// Kephri
		NpcID.TOA_KEPHRI_BOSS_SHIELDED, NpcID.TOA_KEPHRI_BOSS_WEAK, NpcID.TOA_KEPHRI_BOSS_ENRAGE, NpcID.TOA_KEPHRI_BOSS_DEAD,
		// Ba-Ba
		NpcID.TOA_BABA, NpcID.TOA_BABA_COFFIN, NpcID.TOA_BABA_DIGGING,
		// Wardens - both forms, all three phases
		NpcID.TOA_WARDEN_ELIDINIS_PHASE1_INACTIVE, NpcID.TOA_WARDEN_TUMEKEN_PHASE1_INACTIVE,
		NpcID.TOA_WARDEN_ELIDINIS_PHASE1, NpcID.TOA_WARDEN_TUMEKEN_PHASE1,
		NpcID.TOA_WARDEN_ELIDINIS_PHASE2_MAGE, NpcID.TOA_WARDEN_ELIDINIS_PHASE2_RANGE,
		NpcID.TOA_WARDEN_TUMEKEN_PHASE2_MAGE, NpcID.TOA_WARDEN_TUMEKEN_PHASE2_RANGE,
		NpcID.TOA_WARDEN_ELIDINIS_PHASE3_INACTIVE, NpcID.TOA_WARDEN_TUMEKEN_PHASE3_INACTIVE,
		NpcID.TOA_WARDEN_ELIDINIS_PHASE3, NpcID.TOA_WARDEN_TUMEKEN_PHASE3,
		NpcID.TOA_WARDEN_ELIDINIS_PHASE3_CHARGING, NpcID.TOA_WARDEN_TUMEKEN_PHASE3_CHARGING,
		// Wardens' obelisk - the phase 1 target, and what the HUD bar shows for that phase
		NpcID.TOA_WARDENS_P1_OBELISK_NPC_INACTIVE, NpcID.TOA_WARDENS_P1_OBELISK_NPC,
		NpcID.TOA_WARDENS_P2_OBELISK_NPC,
		// Not bosses, but each drives a HUD of its own. The palm's five ids share one name and only
		// one is in the room at a time, so nativeHudHp()'s name match can't cross them.
		11706, 11707,
		NpcID.TOA_CRONDIS_TREE_1, NpcID.TOA_CRONDIS_TREE_2, NpcID.TOA_CRONDIS_TREE_3,
		NpcID.TOA_CRONDIS_TREE_4, NpcID.TOA_CRONDIS_TREE_5
	));

	/**
	 * The Gemstone Crab and the remains it leaves - a public group encounter with participation-based
	 * rewards, so it is grey-out exempt, and percent-only in isPercentOnlyNpc().
	 */
	private static final Set<Integer> GEMSTONE_CRAB_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.GEMSTONE_CRAB, NpcID.GEMSTONE_CRAB_REMAINS
	));

	/** Encounters where loot follows participation, not the kill - exempt from greyOutOtherPlayerDamage. */
	private static final Set<Integer> COMMUNAL_LOOT_NPC_IDS = new HashSet<>(Arrays.asList(
		NpcID.HUEY_HEAD, NpcID.HUEY_HEAD_RESPAWN_PLACEHOLDER, NpcID.HUEY_HEAD_INVULNERABLE,
		NpcID.HUEY_HEAD_DEFEATED, NpcID.HUEY_HEAD_ENRAGED,
		NpcID.HUEY_TAIL, NpcID.HUEY_TAIL_BROKEN,
		NpcID.HUEY_BODY_PART, NpcID.HUEY_BODY_PART_BROKEN,
		NpcID.ZALCANO, NpcID.ZALCANO_WEAK
	));

	/** Names for the rest of the OSRS Wiki's Ironman group-loot exemption list not covered by ID above. */
	private static final Set<String> COMMUNAL_LOOT_NAMES = new HashSet<>(Arrays.asList(
		"callisto", "venenatis", "vet'ion",
		"blood moon", "blue moon", "eclipse moon",
		"nex", "the nightmare", "phosani's nightmare",
		"branda the fire queen", "eldric the ice king",
		"yama", "tempoross", "wintertodt"
	));

	/** Region IDs for every Theatre of Blood room - blanket communal-loot exemption. */
	private static final Set<Integer> TOB_REGION_IDS = new HashSet<>(Arrays.asList(
		14642, 12869, 12613, 13125, 13122, 13123, 13379, 12612, 12611, 12867
	));

	/** Region IDs for every room of Tombs of Amascut - same rationale as TOB_REGION_IDS. */
	private static final Set<Integer> TOA_REGION_IDS = new HashSet<>(Arrays.asList(
		14160, 15698, 15700, 14162, 14164, 15186, 15188, 14674, 14676, 15184, 15696, 14672
	));

	/** ToA room region -> that path's level varbit; Wardens/Nexus/Tomb are absent, no path level applies. */
	private static final Map<Integer, Integer> TOA_PATH_LEVEL_VARBITS = new HashMap<>();

	static
	{
		TOA_PATH_LEVEL_VARBITS.put(14674, VarbitID.TOA_CLIENT_HET_LEVEL);       // Het
		TOA_PATH_LEVEL_VARBITS.put(14676, VarbitID.TOA_CLIENT_HET_LEVEL);       // Akkha
		TOA_PATH_LEVEL_VARBITS.put(15186, VarbitID.TOA_CLIENT_APMEKEN_LEVEL);   // Apmeken
		TOA_PATH_LEVEL_VARBITS.put(15188, VarbitID.TOA_CLIENT_APMEKEN_LEVEL);   // Ba-Ba
		TOA_PATH_LEVEL_VARBITS.put(14162, VarbitID.TOA_CLIENT_SCABARAS_LEVEL);  // Scabaras
		TOA_PATH_LEVEL_VARBITS.put(14164, VarbitID.TOA_CLIENT_SCABARAS_LEVEL);  // Kephri
		TOA_PATH_LEVEL_VARBITS.put(15698, VarbitID.TOA_CLIENT_CRONDIS_LEVEL);   // Crondis
		TOA_PATH_LEVEL_VARBITS.put(15700, VarbitID.TOA_CLIENT_CRONDIS_LEVEL);   // Zebak
	}

	/**
	 * ToA NPCs that take no raid scaling and return their base row untouched - measured in-game rather
	 * than sourced, so see CLAUDE.md before adding or removing an id. An NPC with no npc_hp.csv row at
	 * all resolves to -1 and shows a percentage, which is how one opts out of a number entirely.
	 */
	private static final Set<Integer> TOA_STATIC_HP_NPC_IDS = new HashSet<>(Arrays.asList(
		11709, 11712,   // Baboon Brawler
		11710, 11713,   // Baboon Thrower
		11711, 11714,   // Baboon Mage
		11715,          // Baboon Shaman
		11716,          // Volatile Baboon
		11717,          // Cursed Baboon
		11697,          // Scarab - Scabaras puzzle room
		11723,          // Scarab - Kephri's room
		11727,          // Agile Scarab - Kephri's room, measured 30 on the nose
		11705,          // Crocodile - Crondis
		11781,          // Baboon - Ba-Ba's room, not the wave room
		11728, 11729    // Egg - Kephri
	));

	/**
	 * Het's Seal, the Path of Het objective, by party size (index 0 = solo). A table because the wiki has no
	 * clean formula for it - the steps run 106, 96, 96, 95, 96, 96, 96 - and raid level and invocations do
	 * not affect it at all. Absent from npc_hp.csv entirely, hence the table here.
	 */
	private static final int[] HET_SEAL_HP_BY_PARTY_SIZE = {119, 225, 313, 417, 512, 608, 704, 800};
	private static final Set<Integer> HET_SEAL_NPC_IDS = new HashSet<>(Arrays.asList(11706, 11707));

	/** ToA party slot varbits - a nonzero slot is an occupied one, same set core's own LootTrackerPlugin counts. */
	private static final int[] TOA_PARTY_SLOT_VARBITS = {
		VarbitID.TOA_CLIENT_P0, VarbitID.TOA_CLIENT_P1, VarbitID.TOA_CLIENT_P2, VarbitID.TOA_CLIENT_P3,
		VarbitID.TOA_CLIENT_P4, VarbitID.TOA_CLIENT_P5, VarbitID.TOA_CLIENT_P6, VarbitID.TOA_CLIENT_P7
	};

	/** Doom of Mokhaiotl's max HP per delve level (index 0 = level 1); 9+ uses DOOM_DEEP_DELVE_HP. */
	private static final int[] DOOM_DELVE_HP = {525, 550, 575, 600, 625, 650, 650, 675};
	private static final int DOOM_DEEP_DELVE_HP = 625;

	/** Invariant middles of the game's two Ironman loot warnings - lowercase, matching Text.standardize(). */
	private static final String[] NO_LOOT_MESSAGES = {
		"not receive kill-credit",
		"don't get loot if other players helped you"
	};

	/** Matches the "Delve level: N duration: ..." message (deep delves report the real level in group 2). */
	private static final Pattern DOOM_DELVE_MESSAGE = Pattern.compile(
		"^Delve level: (\\d+)(?:\\+ \\((\\d+)\\))? duration:");

	/** Menu action every attackable NPC carries; its absence is what marks a talk-only NPC. */
	private static final String ATTACK_ACTION = "Attack";

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private RenderCallbackManager renderCallbackManager;

	@Inject
	private CustomHpBarOverlay overlay;

	@Inject
	private CustomHpBarConfig config;

	@Inject
	private KeyManager keyManager;

	@Inject
	private ConfigManager configManager;

	@Inject
	private HitAttribution hitAttribution;

	/**
	 * Runtime-only show/hide state for "Toggle Names"/"Toggle HP Bars", flipped by the hotkey listeners
	 * below. Not config-backed and not reset on startUp()/shutDown() - a hotkey is a temporary override,
	 * not a setting. Volatile because AWT's key thread writes what the client thread reads.
	 */
	@Getter
	private volatile boolean namesVisible = true;
	@Getter
	private volatile boolean hpBarsVisible = true;
	@Getter
	private volatile boolean weaknessIconsVisible = true;

	private final HotkeyListener toggleNamesHotkeyListener = new HotkeyListener(() -> config.toggleNamesHotkey())
	{
		@Override
		public void hotkeyPressed()
		{
			namesVisible = !namesVisible;
		}
	};

	private final HotkeyListener toggleHpBarsHotkeyListener = new HotkeyListener(() -> config.toggleHpBarsHotkey())
	{
		@Override
		public void hotkeyPressed()
		{
			hpBarsVisible = !hpBarsVisible;
		}
	};

	/** Cached showForSelf - volatile since onConfigChanged isn't guaranteed on the client thread. */
	private volatile boolean suppressSelfOverheads;


	/**
	 * Other players currently eligible for the overhead icon/hitsplat/chat-text replacement self gets -
	 * tracked, or eligible for an always-show name or bar. Recomputed per tick, not per frame: the render
	 * callback needs an answer first. Volatile, swapped as a whole snapshot, since it reads off-thread.
	 */
	private volatile Set<Player> overheadEligiblePlayers = Collections.emptySet();

	/** Whether player's native overhead UI is suppressed, so the overlay owes them a redrawn replacement. */
	boolean isOverheadEligible(Player player)
	{
		return overheadEligiblePlayers.contains(player);
	}

	/**
	 * NPCs with an overhead icon that we draw a bar or name for, recomputed per tick like
	 * overheadEligiblePlayers. Only the ones still showing an icon are suppressed - see isOverheadSuppressed().
	 */
	private volatile Set<NPC> overheadEligibleNpcs = Collections.emptySet();

	/** This tick's overheadEligibleNpcs - the overlay redraws whichever of them isOverheadSuppressed(). */
	Set<NPC> getOverheadEligibleNpcs()
	{
		return overheadEligibleNpcs;
	}

	/**
	 * Whether npc's native overhead UI is suppressed this frame, so the overlay owes it a redrawn icon,
	 * hitsplats and chat. The icon is read live, so a prayer dropping hands it straight back to native.
	 */
	boolean isOverheadSuppressed(NPC npc)
	{
		return overheadEligibleNpcs.contains(npc) && hasOverheadIcon(npc) && client.getHintArrowNpc() != npc;
	}

	/** Whether npc has at least one drawable overhead icon - a pair with both archive and sprite index set. */
	static boolean hasOverheadIcon(NPC npc)
	{
		int[] archives = npc.getOverheadArchiveIds();
		short[] sprites = npc.getOverheadSpriteIds();
		if (archives == null || sprites == null)
		{
			return false;
		}
		for (int i = 0; i < Math.min(archives.length, sprites.length); i++)
		{
			if (archives[i] >= 0 && sprites[i] >= 0)
			{
				return true;
			}
		}
		return false;
	}

	/** Suppresses the native overhead UI (bar, icon, hitsplats, chat) for self and eligible players. */
	private final RenderCallback renderCallback = new RenderCallback()
	{
		@Override
		public boolean addEntity(Renderable renderable, boolean ui)
		{
			if (!ui)
			{
				return true;
			}
			if (renderable == client.getLocalPlayer())
			{
				return !suppressSelfOverheads;
			}
			if (renderable instanceof NPC)
			{
				return !isOverheadSuppressed((NPC) renderable);
			}
			return !overheadEligiblePlayers.contains(renderable);
		}
	};

	/**
	 * Overhead hitsplats per actor, redrawn since renderCallback suppresses the native ones - self,
	 * overheadEligiblePlayers and overheadEligibleNpcs. Copies, not the client's own Hitsplat objects,
	 * which it pools and reuses - see CLAUDE.md.
	 */
	@Getter
	private final Map<Actor, List<OverheadHitsplat>> overheadHitsplats = new ConcurrentHashMap<>();

	/** Actors whose bars are active; value = tick of last valid health-ratio read. */
	@Getter
	private final Map<Actor, Integer> trackedActors = new ConcurrentHashMap<>();

	/** Most-recent [current, max] HP per actor, used while a bar persists past the last live read. */
	@Getter
	private final Map<Actor, int[]> lastKnownHp = new ConcurrentHashMap<>();

	/** Damage-trail state per actor, created lazily only while the bar's own trail toggle is on. */
	private final Map<Actor, TrailState> damageTrails = new ConcurrentHashMap<>();

	/** Damage seen by onHitsplatApplied but not yet by any trail state - seeds a bar's first observed frame. */
	private final Map<Actor, Integer> pendingTrailDamage = new ConcurrentHashMap<>();

	/** NPCs mid death-fade, keyed to the wall-clock ms their death was observed - see beginDeathFade(). */
	@Getter
	private final Map<Actor, Long> deathFades = new ConcurrentHashMap<>();

	/** Precise current HP per NPC, kept in sync between coarse ratio/scale buckets via hitsplat deltas. */
	@Getter
	private final Map<NPC, Integer> preciseNpcHp = new ConcurrentHashMap<>();

	/** Tick of each NPC's last HP hitsplat - settlePreciseHp() waits HITSPLAT_SETTLE_TICKS past it. */
	private final Map<NPC, Integer> lastHpHitsplatTick = new ConcurrentHashMap<>();

	/** Ticks after a hitsplat before its NPC's tally is re-clamped, so a lagging ratio can't undo the hit. */
	private static final int HITSPLAT_SETTLE_TICKS = 2;

	/** NPCs damaged by someone other than the local player since last evicted - powers greyOutOtherPlayerDamage. */
	private final Set<NPC> otherPlayerDamaged = ConcurrentHashMap.newKeySet();

	/** Tick of the most recent status hitsplat, per effect per actor - the only signal for NPCs and players. */
	private final Map<Actor, Map<StatusEffect, Integer>> statusEffectTicks = new ConcurrentHashMap<>();

	/** Cached compiled filter patterns to avoid regex compilation on every tracking check. */
	private String cachedFilterString = "";
	private List<Pattern> cachedPatterns = new ArrayList<>();

	/** Same, for the other-player blacklist - separate so one filter's edits don't invalidate the other. */
	private String cachedPlayerFilterString = "";
	private List<Pattern> cachedPlayerPatterns = new ArrayList<>();

	/** isTrackedNpc() result per NPC, cached for one game tick rather than recomputed every frame. */
	private int trackedNpcCacheTick = Integer.MIN_VALUE;
	private final Map<NPC, Boolean> trackedNpcCache = new ConcurrentHashMap<>();

	/** Debug-only: ToA NPC ids already logged this room, so logToaScaling() reports each once. */
	private final Set<Integer> toaLoggedNpcIds = new HashSet<>();
	private int toaLoggedRegion = -1;

	/** Debug-only: last boss-HUD reading logged, so logToaBossHud() reports each boss and phase once. */
	private int loggedHudMaxHp = -1;

	/** Debug-only: last reported party slot line, so logToaParty() reports a change once. */
	private String loggedToaParty;
	private String loggedHudName;

	/** Shield remaining per shielded Doom. Derived: the pool is never transmitted - see CLAUDE.md. */
	private final Map<NPC, Integer> doomShielded = new ConcurrentHashMap<>();

	/** Tick the current charge started, per NPC; absent means nothing is charging. */
	private final Map<NPC, Integer> chargeStart = new ConcurrentHashMap<>();

	/** Tick a charge was force-closed, per NPC. Its spotanim outlives that by a tick - see closeCharge(). */
	private final Map<NPC, Integer> chargeClosedTick = new ConcurrentHashMap<>();

	/** Tick each Doom form last changed - the native bar trails the swap by one. See updatePreciseHp(). */
	private final Map<NPC, Integer> doomFormChangedTick = new ConcurrentHashMap<>();

	/** Whether each sprite override is currently applied, so a sync only runs when one actually flips. */
	private boolean chargeOverrideApplied;
	private boolean shieldOverrideApplied;

	/** Whether any shielded form is in the scene; Kephri spawns shielded, so no transform announces her. */
	private boolean shieldedNpcPresent;

	/** Tick a shield window last closed. The native bar lingers at 0 briefly, so the override outlasts it. */
	private int shieldEndedTick = Integer.MIN_VALUE;

	/** Same for the charge window - a native bar that outlives ours must not flash through behind it. */
	private int chargeEndedTick = Integer.MIN_VALUE;

	/** Flares whose HP is seeded and then tracked by hitsplat alone - their reported bar is a different one. */
	private final Set<NPC> seededFlares = Collections.newSetFromMap(new ConcurrentHashMap<>());

	/** Phase transitions Yama has finished this fight, counted off YAMA_TRANSITION_PHASE's rising edge. */
	private int yamaTransitions;
	private boolean yamaTransitioning;

	/** Tick each NPC last left Doom's shielded form - see isDeadNotSettling(). */
	private final Map<NPC, Integer> doomShieldEndedTick = new ConcurrentHashMap<>();

	/** Debug-only: damage per live ToA NPC as {total, lastHit, hits, healthScale}, dumped on death. */
	private final Map<NPC, int[]> toaDamageTally = new ConcurrentHashMap<>();
	private final Set<NPC> toaTallyLogged = ConcurrentHashMap.newKeySet();


	/** Tick the local player last took a damage hitsplat - gates crediting attackers in onGameTick. */
	private int lastSelfHitTick = Integer.MIN_VALUE / 2;

	/** Cached because Quest.getState() runs a client script; refreshed on login and MM2 progress changes. */
	private boolean mm2Complete;

	/** Current Doom of Mokhaiotl delve level, indexes DOOM_DELVE_HP - advanced via onChatMessage/DOOM_DELVE_MESSAGE. */
	private int doomDelveLevel = 1;

	/** Latched once per game tick, exactly as core PrayerPlugin latches prayersActive - never sampled mid-tick. */
	private boolean prayerActive;

	/** Wall-clock ms the last GameTick was observed - powers tickProgress(), the Prayer bar's sweeping tick timer. */
	private long lastTickTimeMs = System.currentTimeMillis();

	/** Run energy last seen by trackRunEnergyChange(), for detecting the next decrease. -1 = never sampled. */
	private int lastRunEnergyValue = -1;

	/** Wall-clock ms run energy last actively decreased; ticks aren't continuous across instances. */
	private long lastRunEnergyDrainMs = Long.MIN_VALUE;

	/** Whether a BLEED_END_VARCS entry was still counting down last time it was read - see isSelfBleeding(). */
	private boolean bleedEndVarcCounting;

	/** Tick a varc-timed bleed was last seen to end; bleed hitsplats at or before it belong to that finished bleed. */
	private int bleedEndedTick = Integer.MIN_VALUE;

	/** Live HP/boss name from the native boss HP HUD - preferred over every other HP source. */
	private String nativeHudBossName;

	/**
	 * nativeHudBossName with HUD_NAME_SUFFIX removed, or null when there was nothing to remove. Consulted
	 * only after the exact comparison fails, and only the HUD side is stripped - stripping the actor's too
	 * would let "Great Olm (Left claw)" answer to Olm's own HUD figure. A field since nativeHudHp() is hot.
	 */
	private String nativeHudBossBaseName;
	private int nativeHudCurrentHp;
	private int nativeHudMaxHp;

	/**
	 * One-time rewrite of the checkbox pairs that became dropdowns. Each dropdown kept its "show"
	 * partner's key, so the stored "true"/"false" would not parse and would silently read as the
	 * default - the migration has to run before anything reads config. See CLAUDE.md.
	 */
	private void migrateMergedConfigItems()
	{
		if (configManager.getConfiguration(CONFIG_GROUP, CONFIG_MIGRATION_KEY) != null)
		{
			return;
		}

		migrateVisibility("showForSelf", "alwaysShowHpBar");
		migrateVisibility("showSpecialAttackBar", "alwaysShowSpecialBar");
		migrateVisibility("showForPlayers", "alwaysShowPlayerBar");
		migrateVisibility("showPlayerName", "alwaysShowPlayerName");
		migrateVisibility("showNpcName", "alwaysShowNpcName");

		migrateThreeWay("showPrayerBar", "hidePrayerBarWhenInactive", "WHILE_PRAYING",
			"alwaysShowPrayerBar", "ALWAYS", "TRACKED");
		migrateThreeWay("showPrayerTickTimer", "hidePrayerTickTimerWhenInactive", "WHILE_PRAYING",
			null, null, "ALWAYS");
		migrateThreeWay("showRunEnergyBar", "alwaysShowRunBar", "ALWAYS", null, null, "WHILE_DRAINING");

		migrateThreeWay("playerDamageTrail", "playerDamageTrailMatchBar", "MATCH_BAR", null, null, "CUSTOM");
		migrateThreeWay("targetDamageTrail", "targetDamageTrailMatchBar", "MATCH_BAR", null, null, "CUSTOM");
		migrateThreeWay("otherPlayerDamageTrail", "otherPlayerDamageTrailMatchBar", "MATCH_BAR", null, null,
			"CUSTOM");

		migrateThreeWay("showNpcWeaknessIcon", "showNpcWeaknessPercent", "ICON_AND_PERCENT", null, null, "ICON");

		migrateStatusEffect("selfColorByStatusEffect", "selfShowStatusIcon");
		migrateStatusEffect("targetColorByStatusEffect", "targetShowStatusIcon");

		migrateAggressive();
		migrateFlagToZero("truncateNpcNames", "npcNameMaxLength", 16);

		configManager.setConfiguration(CONFIG_GROUP, CONFIG_MIGRATION_KEY, true);
		log.debug("Migrated merged config items to their dropdown equivalents");
	}

	/** Postdates the mergedItemsMigrated marker, so it runs on the old key's presence instead. */
	private void migrateNpcBarVisibility()
	{
		if (Boolean.FALSE.equals(oldFlag("alwaysShowNpcBar")))
		{
			configManager.setConfiguration(CONFIG_GROUP, "showNpcBar", "TRACKED");
		}
		configManager.unsetConfiguration(CONFIG_GROUP, "alwaysShowNpcBar");
	}

	/** A "show" plus "always show" pair. Absent keys leave the new item alone, so defaults still apply. */
	private void migrateVisibility(String showKey, String alwaysKey)
	{
		migrateThreeWay(showKey, alwaysKey, "ALWAYS", null, null, "TRACKED");
	}

	/**
	 * The general shape: off when the "show" key was false, otherwise the first matching modifier's
	 * value, else fallback. secondKey/secondValue are optional and checked after firstKey.
	 */
	private void migrateThreeWay(String showKey, String firstKey, String firstValue,
		String secondKey, String secondValue, String fallback)
	{
		Boolean shown = oldFlag(showKey);
		if (shown == null)
		{
			return;
		}

		String value;
		if (!shown)
		{
			value = isOffValueNever(showKey) ? "NEVER" : "OFF";
		}
		else if (Boolean.TRUE.equals(oldFlag(firstKey)))
		{
			value = firstValue;
		}
		else if (secondKey != null && Boolean.TRUE.equals(oldFlag(secondKey)))
		{
			value = secondValue;
		}
		else
		{
			value = fallback;
		}

		configManager.setConfiguration(CONFIG_GROUP, showKey, value);
		configManager.unsetConfiguration(CONFIG_GROUP, firstKey);
		if (secondKey != null)
		{
			configManager.unsetConfiguration(CONFIG_GROUP, secondKey);
		}
	}

	/** The two aggressive colour checkboxes, which kept the names one's key. */
	private void migrateAggressive()
	{
		Boolean names = oldFlag("colorAggressiveNpcNames");
		Boolean bars = oldFlag("colorAggressiveNpcBars");
		if (names == null && bars == null)
		{
			return;
		}

		boolean namesOn = Boolean.TRUE.equals(names);
		boolean barsOn = Boolean.TRUE.equals(bars);
		configManager.setConfiguration(CONFIG_GROUP, "colorAggressiveNpcNames",
			namesOn && barsOn ? "BOTH" : namesOn ? "NAMES" : barsOn ? "BARS" : "OFF");
		configManager.unsetConfiguration(CONFIG_GROUP, "colorAggressiveNpcBars");
	}

	/**
	 * A checkbox folded into the number beside it, where 0 now means off. The number keeps whatever
	 * the user had, so only the disabled case needs writing - and it has to be written, since the
	 * stored number would otherwise switch the feature back on.
	 */
	private void migrateFlagToZero(String flagKey, String numberKey, int enabledDefault)
	{
		Boolean flag = oldFlag(flagKey);
		if (flag == null)
		{
			return;
		}

		if (!flag)
		{
			configManager.setConfiguration(CONFIG_GROUP, numberKey, 0);
		}
		else if (configManager.getConfiguration(CONFIG_GROUP, numberKey) == null)
		{
			configManager.setConfiguration(CONFIG_GROUP, numberKey, enabledDefault);
		}
		configManager.unsetConfiguration(CONFIG_GROUP, flagKey);
	}

	/** The two status-effect enums use OFF rather than NEVER, and combine into four states. */
	private void migrateStatusEffect(String tintKey, String iconKey)
	{
		Boolean tint = oldFlag(tintKey);
		Boolean icon = oldFlag(iconKey);
		if (tint == null && icon == null)
		{
			return;
		}

		boolean tintOn = !Boolean.FALSE.equals(tint);
		boolean iconOn = !Boolean.FALSE.equals(icon);
		configManager.setConfiguration(CONFIG_GROUP, tintKey,
			tintOn && iconOn ? "BOTH" : tintOn ? "TINT" : iconOn ? "ICON" : "OFF");
		configManager.unsetConfiguration(CONFIG_GROUP, iconKey);
	}

	/** Which enums spell their off state NEVER - the visibility ones - rather than OFF. */
	private static boolean isOffValueNever(String showKey)
	{
		return !showKey.endsWith("DamageTrail") && !showKey.equals("showNpcWeaknessIcon");
	}

	/** A stored boolean from before the merge, or null if the user never set it. */
	private Boolean oldFlag(String key)
	{
		String raw = configManager.getConfiguration(CONFIG_GROUP, key);
		return raw == null ? null : Boolean.valueOf("true".equalsIgnoreCase(raw));
	}

	@Provides
	CustomHpBarConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(CustomHpBarConfig.class);
	}

	@Override
	protected void startUp()
	{
		migrateMergedConfigItems();
		migrateNpcBarVisibility();
		suppressSelfOverheads = config.showForSelf().shown();
		overlayManager.add(overlay);
		renderCallbackManager.register(renderCallback);
		keyManager.registerKeyListener(toggleNamesHotkeyListener);
		keyManager.registerKeyListener(toggleHpBarsHotkeyListener);
		clientThread.invokeLater(this::syncNativeBarOverrides);
	}

	@Override
	protected void shutDown()
	{
		renderCallbackManager.unregister(renderCallback);
		overlayManager.remove(overlay);
		keyManager.unregisterKeyListener(toggleNamesHotkeyListener);
		keyManager.unregisterKeyListener(toggleHpBarsHotkeyListener);
		clearSceneActorState();
		statusEffectTicks.clear();
		lastSelfHitTick = Integer.MIN_VALUE / 2;
		mm2Complete = false;
		doomDelveLevel = 1;
		setNativeHudBossName(null);
		prayerActive = false;
		lastTickTimeMs = System.currentTimeMillis();
		bleedEndVarcCounting = false;
		bleedEndedTick = Integer.MIN_VALUE;
		trackedNpcCacheTick = Integer.MIN_VALUE;
		toaLoggedNpcIds.clear();
		toaLoggedRegion = -1;
		loggedHudMaxHp = -1;
		loggedToaParty = null;
		loggedHudName = null;
		clientThread.invoke(() -> removeSpriteOverride(NativeHealthBarSprites.ALL));
	}

	/**
	 * Drops every per-actor record. A world hop or logout removes the scene's actors without despawn events,
	 * so without this their bars drew on at stale coordinates until the persist timer ran out.
	 */
	private void clearSceneActorState()
	{
		trackedActors.clear();
		lastKnownHp.clear();
		damageTrails.clear();
		pendingTrailDamage.clear();
		deathFades.clear();
		preciseNpcHp.clear();
		lastHpHitsplatTick.clear();
		doomShielded.clear();
		chargeStart.clear();
		chargeClosedTick.clear();
		seededFlares.clear();
		doomFormChangedTick.clear();
		doomShieldEndedTick.clear();
		otherPlayerDamaged.clear();
		statusEffectTicks.keySet().removeIf(actor -> actor != client.getLocalPlayer());
		overheadHitsplats.clear();
		overheadEligiblePlayers = Collections.emptySet();
		overheadEligibleNpcs = Collections.emptySet();
		trackedNpcCache.clear();
		toaDamageTally.clear();
		toaTallyLogged.clear();
		hitAttribution.reset();
	}

	/** Whether actor is still the object its scene holds at its index - see clearSceneActorState(). */
	private static boolean isInScene(Actor actor)
	{
		WorldView wv = actor.getWorldView();
		if (wv == null)
		{
			return false;
		}
		if (actor instanceof NPC)
		{
			return wv.npcs().byIndex(((NPC) actor).getIndex()) == actor;
		}
		return !(actor instanceof Player) || wv.players().byIndex(((Player) actor).getId()) == actor;
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!"customhpbar".equals(event.getGroup()))
		{
			return;
		}

		if ("hideNativeBar".equals(event.getKey()) || "showPrayerBar".equals(event.getKey())
			|| "showForSelf".equals(event.getKey())
			|| "showNpcShieldBar".equals(event.getKey()) || "showNpcChargeBar".equals(event.getKey()))
		{
			clientThread.invokeLater(this::syncNativeBarOverrides);
		}

		if ("showForSelf".equals(event.getKey()))
		{
			suppressSelfOverheads = config.showForSelf().shown();
		}
	}

	/**
	 * Scene reloads can rebuild the client's health-bar render cache without re-consulting our sprite
	 * overrides, letting the native bar flash through. Re-assert on every LOADING -> LOGGED_IN transition,
	 * not just on config changes.
	 */
	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.HOPPING || event.getGameState() == GameState.LOGIN_SCREEN)
		{
			clearSceneActorState();
		}
		if (event.getGameState() == GameState.LOGGED_IN)
		{
			clientThread.invokeLater(this::syncNativeBarOverrides);
			clientThread.invokeLater(this::refreshMm2Complete);
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		if (event.getVarbitId() == VarbitID.MM2_PROGRESS)
		{
			clientThread.invokeLater(this::refreshMm2Complete);
		}
	}

	private void refreshMm2Complete()
	{
		mm2Complete = Quest.MONKEY_MADNESS_II.getState(client) == QuestState.FINISHED;
	}

	/** Recomputes native-sprite overrides from hideNativeBar, showPrayerBar and showForSelf together. */
	private void syncNativeBarOverrides()
	{
		// Removal still spans ALL, not HEALTH_ONLY: whatever the last sync applied has to come back
		// off, including the mechanic bars an older build of this method blanked.
		removeSpriteOverride(NativeHealthBarSprites.ALL);
		if (config.hideNativeBar())
		{
			applySpriteOverride(NativeHealthBarSprites.HEALTH_ONLY);
		}
		// While our own bar shows, renderCallback already suppresses self's whole native overhead bundle,
		// Prayer bar included - and PRAYER carries SHIELD, so blanking it here would cost every NPC's
		// native shield bar (Doom, Kephri) for nothing.
		else if (config.showPrayerBar() != CustomHpBarConfig.PrayerBarVisibility.NEVER && !suppressSelfOverheads)
		{
			applySpriteOverride(NativeHealthBarSprites.PRAYER);
		}

		// Our shield bar replaces the native one, but only for as long as the window is open - SHIELD is
		// the native Prayer bar's sprite set too, so a standing override would cost that bar entirely.
		shieldOverrideApplied = shieldOverrideWanted();
		if (shieldOverrideApplied)
		{
			applySpriteOverride(NativeHealthBarSprites.SHIELD);
		}

		// Same rule for the charge bar: only while ours is drawing, so nothing we draw no replacement
		// for loses its own bar. See CLAUDE.md.
		chargeOverrideApplied = chargeOverrideWanted();
		if (chargeOverrideApplied)
		{
			applySpriteOverride(NativeHealthBarSprites.CHARGE);
		}
	}

	private boolean chargeOverrideWanted()
	{
		return config.showNpcChargeBar()
			&& (!chargeStart.isEmpty() || client.getTickCount() - chargeEndedTick <= SHIELD_SETTLE_TICKS);
	}

	private boolean shieldOverrideWanted()
	{
		return config.showNpcShieldBar()
			&& (shieldedNpcPresent || client.getTickCount() - shieldEndedTick <= SHIELD_SETTLE_TICKS);
	}

	/** Re-syncs only when an override actually flips - a charge window opens and closes several times a fight. */
	private void syncSecondaryOverrides()
	{
		if (chargeOverrideWanted() != chargeOverrideApplied || shieldOverrideWanted() != shieldOverrideApplied)
		{
			syncNativeBarOverrides();
		}
	}

	/** Overrides every sprite ID with a transparent pixel - client-wide, not per-actor. */
	private void applySpriteOverride(int[] spriteIds)
	{
		SpritePixels transparent = client.createSpritePixels(new int[]{0}, 1, 1);
		for (int spriteId : spriteIds)
		{
			client.getSpriteOverrides().put(spriteId, transparent);
		}
		client.resetHealthBarCaches();
	}

	private void removeSpriteOverride(int[] spriteIds)
	{
		for (int spriteId : spriteIds)
		{
			client.getSpriteOverrides().remove(spriteId);
		}
		client.resetHealthBarCaches();
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied event)
	{
		Actor actor = event.getActor();
		Hitsplat hitsplat = event.getHitsplat();

		// Captured regardless of hitsplat type (unlike HP tracking below) - a redrawn hitsplat should show for
		// anything the native client would, e.g. PRAYER_DRAIN. overheadEligiblePlayers being tick-granular, a
		// player who just became eligible can miss their first splat; accepted.
		if (actor == client.getLocalPlayer() || (actor instanceof Player && overheadEligiblePlayers.contains(actor))
			|| (actor instanceof NPC && overheadEligibleNpcs.contains(actor)))
		{
			overheadHitsplats.computeIfAbsent(actor, k -> new CopyOnWriteArrayList<>())
				.add(new OverheadHitsplat(hitsplat.getHitsplatType(), hitsplat.getAmount(),
					hitsplat.getDisappearsOnGameCycle()));
		}

		// Every hitsplat, before the HP-type gate below - other players' hits are judged in onGameTick().
		hitAttribution.onHitsplatApplied(actor, hitsplat);

		// A hitsplat existing at all doesn't mean HP changed (e.g. PRAYER_DRAIN), so only
		// trackable types drive HP tracking/caching below.
		if (!isTrackableHitsplat(hitsplat.getHitsplatType()))
		{
			return;
		}

		// Before cacheHp() below, so updatePreciseHp()'s clamp is the last word on this tick - see
		// CLAUDE.md ("precise NPC HP oscillates"). Applying the delta after the clamp double-counts
		// the hitsplat whenever getHealthRatio() has already caught up with it.
		if (actor instanceof NPC)
		{
			restartBurrowedCharge((NPC) actor, hitsplat);
			applyShieldDamage((NPC) actor, hitsplat);
			applyHitsplatDamage((NPC) actor, hitsplat);
			tallyToaDamage((NPC) actor, hitsplat);
		}

		// The only record of a hit landed before the bar's first drawn frame - without it a kill
		// from full HP has no earlier fraction to trail from, which is the exact case issue #36
		// reports as janky. Consumed once, by whichever frame draws this actor next.
		if (hitsplat.getAmount() > 0 && anyDamageTrailEnabled())
		{
			pendingTrailDamage.merge(actor, hitsplat.getAmount(), Integer::sum);
		}

		// A landed hitsplat is stronger proof of a valid combat target than isAttackableNpc() -
		// covers no-attack-option NPCs like ToB's Supporting Pillars. See CLAUDE.md.
		boolean trackable = actor instanceof NPC ? isTrackedNpc((NPC) actor) : isTrackedType(actor);
		if (trackable)
		{
			track(actor, client.getTickCount());
		}

		if (actor == client.getLocalPlayer() && DAMAGE_HITSPLATS.contains(hitsplat.getHitsplatType()))
		{
			lastSelfHitTick = client.getTickCount();
		}

		// A hit you dealt to someone else - Hitsplat.isMine(), which includes BLOCK_ME - keeps your own bar's
		// clock refreshed while you take no damage yourself. Without it the bar can expire mid-fight against
		// something that never hits back.
		Player localPlayer = client.getLocalPlayer();
		if (actor != localPlayer && hitsplat.isMine() && isTrackedType(localPlayer))
		{
			track(localPlayer, client.getTickCount());
		}

		trackStatusEffect(actor, hitsplat.getHitsplatType());

		// Hide the bar the instant the killing blow lands, rather than waiting out
		// persistTicks()/the death animation - see isConfirmedDead().
		if (isDeadNotSettling(actor))
		{
			logToaDeathTally(actor);
			beginDeathFade(actor);
			evict(actor);
		}
	}

	/**
	 * Records the tick a status-effect hitsplat landed, for any actor - other players' status
	 * effects have no varp to read, so this hitsplat signal is all that's available for them too.
	 */
	private void trackStatusEffect(Actor actor, int hitsplatType)
	{
		StatusEffect effect = STATUS_HITSPLAT_EFFECTS.get(hitsplatType);
		if (effect == null)
		{
			return;
		}

		// Bleed only affects players in OSRS, and activeStatusEffects() only ever reads it for the
		// local player - so recording it for anyone else just accumulates state nothing consumes.
		if (effect == StatusEffect.BLEED && actor != client.getLocalPlayer())
		{
			return;
		}

		statusEffectTicks.computeIfAbsent(actor, k -> new EnumMap<>(StatusEffect.class))
			.put(effect, client.getTickCount());
	}

	private static boolean isTrackableHitsplat(int hitsplatType)
	{
		return hitsplatType == HitsplatID.HEAL
			|| DAMAGE_HITSPLATS.contains(hitsplatType)
			|| STATUS_HITSPLAT_EFFECTS.containsKey(hitsplatType);
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		int currentTick = client.getTickCount();

		// Latched first, before anything else in this handler - tickProgress() measures elapsed
		// wall-clock time since this exact moment, so it must be set at the true start of the tick.
		lastTickTimeMs = System.currentTimeMillis();

		// The only prayer sample there is, exactly as core PrayerPlugin.onGameTick does it.
		prayerActive = isAnyPrayerActive();

		trackRunEnergyChange();

		// isInScene(): a killing blow can despawn its NPC before its tick is judged.
		for (HitAttribution.Verdict verdict : hitAttribution.judgeTick())
		{
			if (verdict.isPlayerHit() && isInScene(verdict.getNpc()))
			{
				otherPlayerDamaged.add(verdict.getNpc());
			}
		}

		// The overlay's render-time check against getDisappearsOnGameCycle() is what actually
		// controls when a hitsplat stops drawing; this just bounds each list's size between prunes.
		int currentCycle = client.getGameCycle();
		for (List<OverheadHitsplat> hitsplats : overheadHitsplats.values())
		{
			hitsplats.removeIf(h -> currentCycle >= h.getDisappearsOnGameCycle());
		}
		// Bounds the map itself - a player who wanders off (no longer eligible) with no hitsplats
		// left to redraw doesn't need an entry kept around; computeIfAbsent recreates it on demand.
		overheadHitsplats.values().removeIf(List::isEmpty);

		// Both animation maps are keyed by Actor, so they need a bound of their own for anything
		// that stops being drawn without ever despawning. The overlay checks elapsed time itself
		// rather than trusting this to have run - this only stops the maps growing.
		long nowMs = System.currentTimeMillis();
		deathFades.entrySet().removeIf(fade ->
		{
			long start = fade.getValue();
			boolean done = nowMs - start >= DEATH_FADE_DURATION_MS || nowMs < start;
			if (done)
			{
				releaseFadeState(fade.getKey());
			}
			return done;
		});
		damageTrails.values().removeIf(trail -> nowMs - trail.lastSeenMs > TRAIL_STALE_MS || nowMs < trail.lastSeenMs);

		// onScriptPostFired only fires while the native HUD is actively updating, so this clears
		// a stale boss name once its widget is hidden/absent - otherwise it would linger forever.
		if (nativeHudBossName != null)
		{
			Widget hudWidget = client.getWidget(InterfaceID.HpbarHud.HP);
			if (hudWidget == null || hudWidget.isHidden())
			{
				setNativeHudBossName(null);
			}
		}

		// Tracking starts on damage, never on a click or aggro - see CLAUDE.md "Discovery paths".
		Actor localPlayer = client.getLocalPlayer();
		if (localPlayer != null)
		{
			if (isTrackedType(localPlayer) && isInCombat(localPlayer) && !trackedActors.containsKey(localPlayer))
			{
				track(localPlayer, currentTick);
			}

			// A hit taken carries no attacker, so whoever is attacking you right then is credited with it.
			if (currentTick - lastSelfHitTick <= SELF_HIT_ATTRIBUTION_TICKS)
			{
				for (NPC npc : client.getTopLevelWorldView().npcs())
				{
					if (npc != null && npc.getInteracting() == localPlayer
							&& isTrackedType(npc) && !trackedActors.containsKey(npc))
					{
						track(npc, currentTick);
					}
				}
			}
		}

		// ConcurrentHashMap.forEach allows safe reads and puts/removes during iteration.
		trackedActors.forEach((actor, lastSeen) ->
		{
			// Backstop for clearSceneActorState(): any other way an actor leaves without a despawn event.
			if (actor != localPlayer && !isInScene(actor))
			{
				clearAnimations(actor);
				evict(actor);
				return;
			}

			// Death first: isTrackedType() already returns false for a corpse, so testing it first
			// swallowed every death before beginDeathFade() could see one. Same eviction either
			// way - only which branch claims it changes.
			if (isDeadNotSettling(actor))
			{
				beginDeathFade(actor);
				evict(actor);
				return;
			}

			// A config toggle may have turned this actor's bar off since it was tracked - evict
			// immediately rather than waiting out the persist timer.
			if (!isTrackedType(actor))
			{
				evict(actor);
				return;
			}

			if (isInCombat(actor))
			{
				track(actor, currentTick);
			}
			else if (currentTick - lastSeen > persistTicks(actor))
			{
				stopTracking(actor);
			}
		});

		// Last, so this tick's tracking additions/evictions above are reflected immediately rather
		// than lagging a further tick behind.
		updateOverheadEligiblePlayers();
		updateOverheadEligibleNpcs();

		trackSecondaryBars();
		settlePreciseHp();

		logToaScaling();
	}

	/**
	 * Recomputes overheadEligiblePlayers: tracked players, always-show name/bar players, and anyone with
	 * a skull or prayer icon - mirroring what CustomHpBarOverlay actually draws, since every player in
	 * here has their native overhead bundle suppressed and needs a replacement drawn for it.
	 */
	private void updateOverheadEligiblePlayers()
	{
		Player localPlayer = client.getLocalPlayer();
		Set<Player> eligible = new HashSet<>();
		for (Actor actor : trackedActors.keySet())
		{
			if (actor instanceof Player && actor != localPlayer)
			{
				eligible.add((Player) actor);
			}
		}

		boolean alwaysShow = config.showPlayerName().always()
			|| config.showForPlayers().always();
		for (Player player : client.getTopLevelWorldView().players())
		{
			if (player == null || player == localPlayer)
			{
				continue;
			}

			// Player Blacklist excludes them here as well as from trackedActors: without this a filtered
			// player's native overhead icon would still be suppressed, with nothing redrawing it.
			if (!isTrackedPlayer(player))
			{
				continue;
			}
			if (alwaysShow && player.getName() != null && !player.getName().isEmpty())
			{
				eligible.add(player);
			}
			else if (player.getSkullIcon() != SkullIcon.NONE || player.getOverheadIcon() != null)
			{
				eligible.add(player);
			}
		}

		overheadEligiblePlayers = eligible.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(eligible);
	}

	/**
	 * Recomputes overheadEligibleNpcs: NPCs with an overhead icon that the overlay draws a bar or name for,
	 * so the native icon can't land on them. Gated on the icon so every other NPC keeps native hitsplats.
	 */
	private void updateOverheadEligibleNpcs()
	{
		boolean alwaysShown = config.showNpcBar().always() || config.showNpcName().always();
		Set<NPC> eligible = new HashSet<>();
		for (NPC npc : client.getTopLevelWorldView().npcs())
		{
			if (npc == null || NATIVE_OVERHEAD_NPC_IDS.contains(npc.getId()) || !hasOverheadIcon(npc))
			{
				continue;
			}
			if (trackedActors.containsKey(npc) || (alwaysShown && isTrackedNpcCached(npc)))
			{
				eligible.add(npc);
			}
		}
		overheadEligibleNpcs = eligible.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(eligible);
	}

	/** Ends active tracking on persist-timeout without clearing lastKnownHp/preciseNpcHp. */
	private void stopTracking(Actor actor)
	{
		trackedActors.remove(actor);
	}

	/** (Re-)marks actor tracked as of tick and caches its HP - what every discovery path does together. */
	private void track(Actor actor, int tick)
	{
		trackedActors.put(actor, tick);
		cacheHp(actor);
	}

	/** NPCs and players persist independently - see the two persist-duration config descriptions. */
	private int persistTicks(Actor actor)
	{
		int seconds = actor instanceof NPC ? config.targetPersistDuration() : config.playerPersistDuration();
		return (int) Math.round(seconds * (1000.0 / MS_PER_TICK));
	}

	private void evict(Actor actor)
	{
		trackedActors.remove(actor);
		lastKnownHp.remove(actor);
		preciseNpcHp.remove(actor);
		lastHpHitsplatTick.remove(actor);
		// A fading corpse keeps its grey/status tint until the fade ends - see releaseFadeState().
		if (!deathFades.containsKey(actor))
		{
			releaseFadeState(actor);
		}
	}

	/** The tint state a death fade keeps alive past evict(), dropped once nothing can draw it. */
	private void releaseFadeState(Actor actor)
	{
		if (trackedActors.containsKey(actor))
		{
			return;
		}
		statusEffectTicks.remove(actor);
		otherPlayerDamaged.remove(actor);
	}

	/** True while actor's native health bar is actively refreshing - governs the persist-duration eviction clock. */
	private boolean isInCombat(Actor actor)
	{
		return actor.getHealthRatio() != -1;
	}

	/**
	 * True once an actor (NPC or player, self included) is confirmed dead - ratio 0 unambiguously means dead,
	 * and its bar should vanish immediately rather than after persistTicks() or the death animation. The
	 * animation keeps reporting 0 for several ticks; persist duration is for actors still alive.
	 */
	static boolean isConfirmedDead(Actor actor)
	{
		return actor.getHealthRatio() == 0;
	}

	/**
	 * The death test every tracking path uses: ratio 0, except while a shield bar is still unwinding.
	 * Guarding only the evict branches is not enough - isTrackedType() evicts off the same reading.
	 */
	private boolean isDeadNotSettling(Actor actor)
	{
		// A 0 on a charge or shield pool is that pool spent, never death - it is not Doom's hitpoints. Without
		// this the sweep evicted him mid-burrow, and evict() drops the precise HP the guarded reads preserve.
		if (actor instanceof NPC && DOOM_ALT_BAR_FORMS.contains(((NPC) actor).getId()))
		{
			return false;
		}

		if (!isConfirmedDead(actor))
		{
			// A real reading is back, so whatever the shield left behind has finished unwinding.
			doomShieldEndedTick.remove(actor);
			return false;
		}

		Integer endedTick = doomShieldEndedTick.get(actor);
		return endedTick == null || client.getTickCount() - endedTick > SHIELD_SETTLE_TICKS;
	}

	/**
	 * Starts an NPC's death fade, if the feature is on and its bar was actually on screen. Called just
	 * before each death evict(), never instead of one, so issue #22's instant-hide gates all still hold.
	 * The "was showing" test stops a kill across the room making a bar appear purely to fade it out.
	 */
	private void beginDeathFade(Actor actor)
	{
		if (!(actor instanceof NPC) || !config.fadeNpcBarOnDeath())
		{
			return;
		}

		// The always-shown NPC bar half mirrors that pass's own conditions exactly - without
		// isTrackedNpcCached() a blacklisted or non-combat NPC would qualify here despite never
		// having had a bar to fade.
		NPC npc = (NPC) actor;
		if (trackedActors.containsKey(npc)
			|| (config.showNpcBar().always() && isTrackedNpcCached(npc)
				&& (isAttackableNpc(npc) || hudDrivenNpc(npc))))
		{
			deathFades.putIfAbsent(npc, System.currentTimeMillis());
		}
	}

	/**
	 * The fraction a bar's damage trail should draw to this frame, always >= the actor's current one.
	 * Frame-driven, so one comparison covers every HP source at once. A drop trails from the previous
	 * frame; a rise, a first sighting, or a gap over TRAIL_STALE_MS snaps rather than animating the miss.
	 */
	double damageTrailFraction(Actor actor, double fraction, int maxHp)
	{
		long now = System.currentTimeMillis();
		Integer pending = pendingTrailDamage.remove(actor);
		TrailState state = damageTrails.get(actor);

		if (state == null || now - state.lastSeenMs > TRAIL_STALE_MS || now < state.lastSeenMs)
		{
			state = new TrailState();
			state.reset(fraction, now);
			damageTrails.put(actor, state);

			if (pending != null && maxHp > 0)
			{
				state.start(Math.min(1.0, fraction + pending / (double) maxHp), fraction, now,
					DAMAGE_TRAIL_HOLD_MS);
			}
			return state.trailAt(now, DAMAGE_TRAIL_DRAIN_MS);
		}

		double trail = state.trailAt(now, DAMAGE_TRAIL_DRAIN_MS);
		if (fraction < state.lastFraction)
		{
			state.start(Math.max(trail, state.lastFraction), fraction, now, DAMAGE_TRAIL_HOLD_MS);
		}
		else if (fraction > state.lastFraction && fraction >= trail)
		{
			// Healing snaps: a trail below the new fill would never be visible anyway, and one
			// above it would read as damage that never happened.
			state.reset(fraction, now);
		}

		state.lastFraction = fraction;
		state.lastSeenMs = now;
		return Math.max(fraction, state.trailAt(now, DAMAGE_TRAIL_DRAIN_MS));
	}

	/** Whether any bar profile has its damage trail on - gates the hitsplat seed when it's all off. */
	private boolean anyDamageTrailEnabled()
	{
		return config.targetDamageTrail().shown() || config.playerDamageTrail().shown()
			|| config.otherPlayerDamageTrail().shown();
	}

	/** Drops trail/fade state that no bar can still be drawing - despawn is the hard end for both. */
	private void clearAnimations(Actor actor)
	{
		damageTrails.remove(actor);
		pendingTrailDamage.remove(actor);
		deathFades.remove(actor);
	}

	/** One damage trail mid-animation: hold at trailStart, then drain to trailTarget. See damageTrailFraction(). */
	private static final class TrailState
	{
		private double lastFraction;
		private double trailStart;
		private double trailTarget;
		private long drainStartMs;
		private long lastSeenMs;

		private void reset(double fraction, long now)
		{
			lastFraction = fraction;
			trailStart = fraction;
			trailTarget = fraction;
			drainStartMs = now;
			lastSeenMs = now;
		}

		private void start(double from, double to, long now, int holdMs)
		{
			trailStart = from;
			trailTarget = to;
			drainStartMs = now + holdMs;
		}

		private double trailAt(long now, int drainMs)
		{
			if (now <= drainStartMs)
			{
				return trailStart;
			}
			if (drainMs <= 0)
			{
				return trailTarget;
			}

			double progress = Math.min(1.0, (now - drainStartMs) / (double) drainMs);
			return trailStart + (trailTarget - trailStart) * progress;
		}
	}

	@Subscribe
	public void onNpcDespawned(NpcDespawned event)
	{
		// Second chance at the tally: on the killing hitsplat getHealthRatio() has usually already
		// read 0, but not guaranteed - a dead NPC despawning is the backstop.
		if (isConfirmedDead(event.getNpc()))
		{
			logToaDeathTally(event.getNpc());
		}
		if (doomShielded.remove(event.getNpc()) != null)
		{
			syncNativeBarOverrides();
		}
		doomShieldEndedTick.remove(event.getNpc());
		seededFlares.remove(event.getNpc());
		chargeStart.remove(event.getNpc());
		chargeClosedTick.remove(event.getNpc());
		doomFormChangedTick.remove(event.getNpc());
		toaDamageTally.remove(event.getNpc());
		toaTallyLogged.remove(event.getNpc());
		hitAttribution.onNpcDespawned(event.getNpc());
		clearAnimations(event.getNpc());
		evict(event.getNpc());
	}

	@Subscribe
	public void onNpcSpawned(NpcSpawned event)
	{
		hitAttribution.onNpcSpawned(event.getNpc());
	}

	@Subscribe
	public void onPlayerDespawned(PlayerDespawned event)
	{
		hitAttribution.onPlayerDespawned(event.getPlayer());
		clearAnimations(event.getPlayer());
		evict(event.getPlayer());
	}

	@Subscribe
	public void onProjectileMoved(ProjectileMoved event)
	{
		hitAttribution.onProjectileMoved(event.getProjectile());
	}

	/** Advances doomDelveLevel from the "Delve level: N duration:" end-of-fight message. */
	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		ChatMessageType type = event.getType();
		if (type != ChatMessageType.SPAM && type != ChatMessageType.GAMEMESSAGE)
		{
			return;
		}

		// Checked for both types: only one of the two wordings has had its type confirmed in-game.
		markLootTaintedFromMessage(event.getMessage());

		if (type != ChatMessageType.GAMEMESSAGE)
		{
			return;
		}

		Matcher matcher = DOOM_DELVE_MESSAGE.matcher(event.getMessage());
		if (!matcher.find())
		{
			return;
		}

		int completedLevel = matcher.group(2) != null
			? Integer.parseInt(matcher.group(2))
			: Integer.parseInt(matcher.group(1));
		doomDelveLevel = completedLevel + 1;
	}

	/** The game's Ironman no-loot warning - an extra source into otherPlayerDamaged, not a replacement. */
	private void markLootTaintedFromMessage(String message)
	{
		if (message == null || !isNoLootMessage(Text.standardize(message)))
		{
			return;
		}

		Player localPlayer = client.getLocalPlayer();
		Actor target = localPlayer == null ? null : localPlayer.getInteracting();
		if (target instanceof NPC)
		{
			otherPlayerDamaged.add((NPC) target);
		}
	}

	private static boolean isNoLootMessage(String standardized)
	{
		for (String fragment : NO_LOOT_MESSAGES)
		{
			if (standardized.contains(fragment))
			{
				return true;
			}
		}
		return false;
	}

	/** Refreshes nativeHudBossName/Current/MaxHp from the boss HP HUD widget, on ScriptID.HP_HUD_UPDATE. */
	@Subscribe
	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() != ScriptID.HP_HUD_UPDATE)
		{
			return;
		}

		int maxHp = client.getVarbitValue(VarbitID.HPBAR_HUD_BASEHP);
		if (maxHp <= 0)
		{
			setNativeHudBossName(null);
			return;
		}

		Widget nameWidget = client.getWidget(InterfaceID.HpbarHud.CREATURE_NAME);
		String rawName = nameWidget != null ? nameWidget.getText() : null;
		String name = rawName != null ? Text.removeTags(rawName) : null;
		if (name == null || name.isEmpty())
		{
			setNativeHudBossName(null);
			return;
		}

		setNativeHudBossName(name);
		nativeHudCurrentHp = client.getVarbitValue(VarbitID.HPBAR_HUD_HP);
		nativeHudMaxHp = maxHp;
	}

	/** The one write point for the HUD boss name, so its stripped form can't drift out of step with it. */
	private void setNativeHudBossName(String name)
	{
		nativeHudBossName = name;
		String base = name == null ? null : HUD_NAME_SUFFIX.matcher(name).replaceAll("").trim();
		nativeHudBossBaseName = base == null || base.isEmpty() || base.equals(name) ? null : base;
	}

	/** [currentHp, maxHp] from the native boss HP HUD if it's showing this actor (matched by name), else null. */
	int[] nativeHudHp(Actor actor)
	{
		if (nativeHudBossName == null)
		{
			return null;
		}

		// The HUD follows whatever's currently being fought, not just the boss, so a targeted minion
		// can briefly leak a real number onto its bar - restrict this path to real bosses in ToA.
		boolean toaHudNpc = actor instanceof NPC && isInsideToa();
		if (toaHudNpc && !TOA_BOSS_NPC_IDS.contains(((NPC) actor).getId()))
		{
			return null;
		}

		String actorName = actor.getName();
		if (actorName == null)
		{
			return null;
		}

		// Het's Seal is the reverse case - parenthetical on the actor, plain on the HUD. Confined to
		// TOA_BOSS_NPC_IDS so "Great Olm (Left claw)" still can't answer to Olm's figure. CLAUDE.md.
		String plainName = Text.removeTags(actorName);
		if (!hudNameMatches(plainName)
			&& !(toaHudNpc && hudNameMatches(HUD_NAME_SUFFIX.matcher(plainName).replaceAll("").trim())))
		{
			return null;
		}

		// Not clamped to max: a shield can overheal past it, and the native HUD reports that verbatim
		// (256/245). drawBarShape() caps the drawn width, so only the number goes above.
		return new int[]{nativeHudCurrentHp, nativeHudMaxHp};
	}

	/**
	 * NPCs whose HP must always read as a percentage, never a number - the native HUD carries a real
	 * current/max for them, but the encounter only ever shows a percentage in game, so resolveMaxHp()
	 * returns -1 for these and the HUD figures survive only as the fraction behind that percentage.
	 */
	boolean isPercentOnlyNpc(NPC npc)
	{
		return GEMSTONE_CRAB_NPC_IDS.contains(npc.getId());
	}

	private void cacheHp(Actor actor)
	{
		int[] hp = readHp(client, actor);
		if (hp != null)
		{
			int[] previous = lastKnownHp.put(actor, hp);
			if (actor instanceof NPC)
			{
				// An identical ratio/scale is the same server reading re-read, not a new one.
				boolean freshRead = previous == null || previous[0] != hp[0] || previous[1] != hp[1];
				updatePreciseHp((NPC) actor, hp[0], hp[1], freshRead);
			}
		}
	}

	/** Single chokepoint for an NPC's max HP - Doom/Vasa first, then ToA's own raid scaling. */
	int resolveNpcMaxHp(int npcId)
	{
		if (DOOM_NPC_IDS.contains(npcId))
		{
			return doomDelveLevel <= DOOM_DELVE_HP.length ? DOOM_DELVE_HP[doomDelveLevel - 1] : DOOM_DEEP_DELVE_HP;
		}
		if (VASA_NPC_IDS.contains(npcId))
		{
			return client.getVarbitValue(VarbitID.RAIDS_CHALLENGE_MODE) == 1 ? VASA_CM_HP : VASA_NORMAL_HP;
		}
		if (HET_SEAL_NPC_IDS.contains(npcId))
		{
			// Straight table lookup - no raid level, no path level, nothing to scale. Clamped
			// because the varbits can only describe an eight-slot party anyway.
			int partySize = Math.min(toaPartySize(), HET_SEAL_HP_BY_PARTY_SIZE.length);
			return HET_SEAL_HP_BY_PARTY_SIZE[partySize - 1];
		}

		int baseHp = NpcMaxHpTable.getMaxHp(npcId);
		if (isInsideToa() && !TOA_STATIC_HP_NPC_IDS.contains(npcId))
		{
			// Minions scale on the party term the same way bosses do, measured against their own
			// deaths in a team - see CLAUDE.md before restoring a percent fallback here.
			return baseHp > 0 ? toaScaledMaxHp(baseHp) : -1;
		}
		return baseHp;
	}

	/**
	 * npc_hp.csv's ToA rows are base (raid level 0, path 0, solo) HP - ToA scales that by party size,
	 * then raid level, then path level, truncating after each - see CLAUDE.md.
	 */
	private int toaScaledMaxHp(int baseHp)
	{
		// Order matters only because each term truncates - see CLAUDE.md.
		int hp = baseHp;

		int partySize = toaPartySize();
		if (partySize >= 2)
		{
			// 2nd and 3rd member add 90% of base each, 4th and beyond 60% each.
			int partyFactor = 9 * Math.min(partySize - 1, 2) + 6 * Math.max(partySize - 3, 0);
			hp += hp * partyFactor / 10;
		}

		hp += hp * (4 * client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL)) / 1000;

		int pathLevel = toaPathLevel();
		if (pathLevel > 0)
		{
			// Level 1 is +8%, each level after +5%.
			hp += hp * (3 + 5 * pathLevel) / 100;
		}

		if (hp <= 100)
		{
			return hp;
		}

		int roundTo = hp > 300 ? 10 : 5;
		return (hp + roundTo / 2) / roundTo * roundTo;
	}

	/**
	 * A form swap is how Doom implements his shield, and the only signal it exists - the pool itself is
	 * never transmitted. Opens and closes the derived shield window.
	 */
	@Subscribe
	public void onNpcChanged(NpcChanged event)
	{
		NPC npc = event.getNpc();
		int oldId = event.getOld() == null ? -1 : event.getOld().getId();

		if (DOOM_NPC_IDS.contains(npc.getId()) || DOOM_NPC_IDS.contains(oldId))
		{
			doomFormChangedTick.put(npc, client.getTickCount());
		}

		// A form change ends whatever the old form was charging - except the swaps into a charging form,
		// which Doom enters partway through a wind-up already in progress.
		if (!DOOM_ALT_BAR_FORMS.contains(npc.getId()))
		{
			closeCharge(npc);
		}

		// The transform is the only signal the shield exists at all, in either direction.
		// The spent pool reads 0 for a tick or two after the swap back, which is the death test's problem
		// as much as the shield's - hence either form, not just the shielded one.
		if (DOOM_ALT_BAR_FORMS.contains(oldId))
		{
			doomShieldEndedTick.put(npc, client.getTickCount());
		}

		if (npc.getId() == NpcID.DOM_BOSS_SHIELDED)
		{
			doomShielded.put(npc, DOOM_SHIELD_HP);
			syncNativeBarOverrides();
		}
		else if (oldId == NpcID.DOM_BOSS_SHIELDED)
		{
			doomShielded.remove(npc);
			shieldEndedTick = client.getTickCount();
			syncNativeBarOverrides();
		}
		else
		{
			syncSecondaryOverrides();
		}
	}

	/**
	 * Opens the charge window on the wind-up, which is a tick ahead of the spotanim that rides the bar.
	 * getHealthRatio() never reports that bar, so its fill is timed rather than read - see CLAUDE.md.
	 */
	@Subscribe
	public void onAnimationChanged(AnimationChanged event)
	{
		hitAttribution.onAnimationChanged(event.getActor());
		if (!(event.getActor() instanceof NPC))
		{
			return;
		}

		NPC npc = (NPC) event.getActor();

		// The wind-up is when the native bar appears - a tick before the spotanim that rides it.
		if (npc.getAnimation() == DOOM_CHARGE_WINDUP_ANIM && config.showNpcChargeBar())
		{
			chargeStart.putIfAbsent(npc, client.getTickCount());
			syncSecondaryOverrides();
		}

		// A hit ends the charge outright, except while shielded, where he resumes it immediately. Closing
		// it here rather than waiting for the spotanim to clear is what stops the bar rebuilding for a tick.
		if (npc.getAnimation() == DOOM_CHARGE_INTERRUPT_ANIM && chargeStart.containsKey(npc))
		{
			if (DOOM_ALT_BAR_FORMS.contains(npc.getId()))
			{
				chargeStart.put(npc, client.getTickCount());
			}
			else
			{
				chargeStart.remove(npc);
				chargeEndedTick = client.getTickCount();
				syncSecondaryOverrides();
			}
		}
	}

	/**
	 * Debug-only: dumps every scaling input and output for each ToA NPC once per room, so a live raid
	 * can be compared against real max HP. getHealthScale() is the bar's own scale, not the max.
	 */
	private void logToaScaling()
	{
		if (!log.isDebugEnabled() || !isInsideToa())
		{
			return;
		}

		int region = localPlayerRegion();
		if (region != toaLoggedRegion)
		{
			toaLoggedRegion = region;
			toaLoggedNpcIds.clear();
		}

		int raidLevel = client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL);
		int pathLevel = toaPathLevel();
		int partySize = toaPartySize();

		logToaParty(region, raidLevel, partySize);
		logToaBossHud(region, raidLevel, pathLevel, partySize);

		for (NPC npc : client.getTopLevelWorldView().npcs())
		{
			if (npc == null || !toaLoggedNpcIds.add(npc.getId()))
			{
				continue;
			}

			int baseHp = NpcMaxHpTable.getMaxHp(npc.getId());
			log.debug("ToA scaling: region={} id={} name={} baseRow={} raidLevel={} pathLevel={} partySize={}"
					+ " scaledMax={} healthRatio={} healthScale={}",
				region, npc.getId(), npc.getName(), baseHp, raidLevel, pathLevel, partySize,
				resolveNpcMaxHp(npc.getId()), npc.getHealthRatio(), npc.getHealthScale());
		}
	}

	/**
	 * Debug-only: the raw party slots behind toaPartySize(), which has only ever been
	 * exercised solo. A miscount there shifts every scaled max in the raid by a constant.
	 */
	private void logToaParty(int region, int raidLevel, int partySize)
	{
		StringBuilder slots = new StringBuilder();
		for (int varbit : TOA_PARTY_SLOT_VARBITS)
		{
			slots.append(slots.length() == 0 ? "" : ",").append(client.getVarbitValue(varbit));
		}

		String line = region + "/" + raidLevel + "/" + partySize + "/" + slots;
		if (line.equals(loggedToaParty))
		{
			return;
		}
		loggedToaParty = line;

		log.debug("ToA party: region={} raidLevel={} partySize={} partyFactor={} slots={}",
			region, raidLevel, partySize, 9 * Math.min(partySize - 1, 2) + 6 * Math.max(partySize - 3, 0),
			slots);
	}

	/**
	 * Debug-only: the boss HP HUD's own numbers, which are the server's -
	 * VarbitID.HPBAR_HUD_HP / HPBAR_HUD_BASEHP, exact where logToaDeathTally() is not. Logged once per
	 * (name, max) pair, alongside what our own formula predicts for the same target.
	 */
	private void logToaBossHud(int region, int raidLevel, int pathLevel, int partySize)
	{
		int hudMaxHp = client.getVarbitValue(VarbitID.HPBAR_HUD_BASEHP);
		if (hudMaxHp <= 0)
		{
			return;
		}

		Widget nameWidget = client.getWidget(InterfaceID.HpbarHud.CREATURE_NAME);
		String hudName = nameWidget == null ? null : nameWidget.getText();
		if (hudMaxHp == loggedHudMaxHp && Objects.equals(hudName, loggedHudName))
		{
			return;
		}
		loggedHudMaxHp = hudMaxHp;
		loggedHudName = hudName;

		Player localPlayer = client.getLocalPlayer();
		Actor target = localPlayer == null ? null : localPlayer.getInteracting();
		NPC targetNpc = target instanceof NPC ? (NPC) target : null;

		log.debug("ToA HUD: region={} hudName={} hudHp={}/{} raidLevel={} pathLevel={} partySize={}"
				+ " fighting={} id={} baseRow={} predictedMax={}",
			region, hudName, client.getVarbitValue(VarbitID.HPBAR_HUD_HP), hudMaxHp,
			raidLevel, pathLevel, partySize,
			targetNpc == null ? null : targetNpc.getName(), targetNpc == null ? -1 : targetNpc.getId(),
			targetNpc == null ? -1 : NpcMaxHpTable.getMaxHp(targetNpc.getId()),
			targetNpc == null ? -1 : resolveNpcMaxHp(targetNpc.getId()));
	}

	/**
	 * Debug-only: accumulates damage dealt to a ToA NPC so logToaDeathTally() can
	 * recover its true max HP from the total, independent of npc_hp.csv and of the scaling formula.
	 */
	private void tallyToaDamage(NPC npc, Hitsplat hitsplat)
	{
		if (!log.isDebugEnabled() || !isInsideToa() || toaTallyLogged.contains(npc)
			|| !DAMAGE_HITSPLATS.contains(hitsplat.getHitsplatType()))
		{
			return;
		}

		int[] tally = toaDamageTally.computeIfAbsent(npc, k -> new int[4]);
		tally[0] += hitsplat.getAmount();
		tally[1] = hitsplat.getAmount();
		tally[2]++;

		// Recorded here rather than at death: the scale only exists while the bar is up.
		if (npc.getHealthScale() > 0)
		{
			tally[3] = npc.getHealthScale();
		}
	}

	/**
	 * Debug-only: on the killing blow, reports total damage taken against what the
	 * table and the scaling formula predicted. The last hit can overkill, so the true max HP is
	 * within (total - lastHit, total] - a few kills of the same NPC narrow that to one number.
	 */
	private void logToaDeathTally(Actor actor)
	{
		if (!log.isDebugEnabled() || !(actor instanceof NPC))
		{
			return;
		}

		NPC npc = (NPC) actor;
		int[] tally = toaDamageTally.remove(npc);
		if (tally == null)
		{
			return;
		}
		toaTallyLogged.add(npc);

		log.debug("ToA death: region={} id={} name={} baseRow={} predictedMax={} raidLevel={} pathLevel={}"
				+ " partySize={} damageTotal={} lastHit={} hits={} healthScale={} trueMaxRange=({}..{}]",
			localPlayerRegion(), npc.getId(), npc.getName(), NpcMaxHpTable.getMaxHp(npc.getId()),
			resolveNpcMaxHp(npc.getId()), client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL),
			toaPathLevel(), toaPartySize(),
			tally[0], tally[1], tally[2], tally[3], tally[0] - tally[1], tally[0]);
	}

	/** Path level (0-6) for the room the player is in, or 0 in the rooms no path level applies to. */
	private int toaPathLevel()
	{
		Integer varbit = TOA_PATH_LEVEL_VARBITS.get(localPlayerRegion());
		return varbit == null ? 0 : client.getVarbitValue(varbit);
	}

	/** Players in the raid, counted from the occupied party slots; never below 1. */
	private int toaPartySize()
	{
		int size = 0;
		for (int varbit : TOA_PARTY_SLOT_VARBITS)
		{
			if (client.getVarbitValue(varbit) != 0)
			{
				size++;
			}
		}
		return Math.max(1, size);
	}

	/** Local player's region ID via WorldPoint.fromLocalInstance() - raw getWorldLocation() breaks in raids. */
	private int localPlayerRegion()
	{
		Player localPlayer = client.getLocalPlayer();
		if (localPlayer == null)
		{
			return -1;
		}
		LocalPoint localPoint = localPlayer.getLocalLocation();
		WorldPoint worldPoint = localPoint == null ? null : WorldPoint.fromLocalInstance(client, localPoint);
		return worldPoint == null ? -1 : worldPoint.getRegionID();
	}

	/** Whether the local player is currently inside Tombs of Amascut - see TOA_REGION_IDS. */
	private boolean isInsideToa()
	{
		return TOA_REGION_IDS.contains(localPlayerRegion());
	}

	/** Whether an NPC's ratio/scale must not re-anchor its tally right now - hitsplats alone carry it. */
	private boolean ignoresBarReading(NPC npc)
	{
		// Shielded and burrowed report a pool that is not hitpoints, and the bar still reports the old
		// form's for a tick after a swap. Taken as real readings these refilled Doom to max mid-burrow and
		// zeroed him leaving it; hitsplats carry his HP through instead - see applyHitsplatDamage().
		// A flare's ratio is pinned full for its whole life - see seedFlareHp().
		return DOOM_ALT_BAR_FORMS.contains(npc.getId())
			|| Integer.valueOf(client.getTickCount()).equals(doomFormChangedTick.get(npc))
			|| seededFlares.contains(npc);
	}

	/**
	 * Clamps each tally into its current reading's bound once its last hitsplat has settled, even when the
	 * reading hasn't changed. HP gained without a hitsplat otherwise sits unseen until death - see CLAUDE.md.
	 */
	private void settlePreciseHp()
	{
		int tick = client.getTickCount();
		for (Map.Entry<NPC, Integer> entry : preciseNpcHp.entrySet())
		{
			NPC npc = entry.getKey();
			Integer lastHit = lastHpHitsplatTick.get(npc);
			if ((lastHit != null && tick - lastHit < HITSPLAT_SETTLE_TICKS) || ignoresBarReading(npc))
			{
				continue;
			}

			int ratio = npc.getHealthRatio();
			int scale = npc.getHealthScale();
			int maxHp = resolveNpcMaxHp(npc.getId());
			if (ratio <= 0 || scale <= 1 || ratio >= scale || maxHp <= 0)
			{
				continue;
			}

			int[] bound = hpBound(maxHp, ratio, scale);
			int tally = entry.getValue();
			int clamped = Math.max(bound[0], Math.min(bound[1], tally));
			if (clamped != tally)
			{
				preciseNpcHp.put(npc, clamped);
			}
		}
	}

	/** Establishes/clamps the precise HP baseline from a fresh ratio/scale read into core's exact bound. */
	private void updatePreciseHp(NPC npc, int ratio, int scale, boolean freshRead)
	{
		if (ignoresBarReading(npc))
		{
			return;
		}

		int maxHp = resolveNpcMaxHp(npc.getId());
		if (maxHp <= 0)
		{
			preciseNpcHp.remove(npc);
			return;
		}

		Integer current = preciseNpcHp.get(npc);
		// A repeat of the last reading carries no new information, so it must not overwrite
		// hitsplat deltas accumulated since - those are strictly fresher than it is.
		if (current != null && !freshRead)
		{
			return;
		}

		if (ratio == 0)
		{
			preciseNpcHp.put(npc, 0);
			return;
		}
		if (ratio == scale)
		{
			preciseNpcHp.put(npc, maxHp);
			return;
		}

		if (scale <= 1)
		{
			// Ratio is always 1 while alive at this scale - it bounds nothing, so only seed a
			// baseline if there isn't one yet rather than pretending the ratio constrains anything.
			if (current == null)
			{
				preciseNpcHp.put(npc, maxHp / 2);
			}
			return;
		}

		// Inverse of the server's ratio = 1 + (scale - 1) * hp / maxHp (see OpponentInfoOverlay) -
		// bounds the true HP to an exact interval, clamped into rather than snapped to. See CLAUDE.md.
		int[] bound = hpBound(maxHp, ratio, scale);
		int minHealth = bound[0];
		int maxHealth = bound[1];

		if (current == null)
		{
			preciseNpcHp.put(npc, (minHealth + maxHealth) / 2);
		}
		else if (current < minHealth)
		{
			preciseNpcHp.put(npc, minHealth);
		}
		else if (current > maxHealth)
		{
			preciseNpcHp.put(npc, maxHealth);
		}
	}

	/** [min, max] true HP for a 0 < ratio < scale reading, with scale > 1. */
	private static int[] hpBound(int maxHp, int ratio, int scale)
	{
		int minHealth = ratio == 1 ? 1 : (maxHp * (ratio - 1) + scale - 2) / (scale - 1);
		int maxHealth = Math.min(maxHp, (maxHp * ratio - 1) / (scale - 1));
		return new int[]{minHealth, maxHealth};
	}

	/**
	 * Adjusts an NPC's precise HP estimate by a hitsplat's damage/heal amount. No-ops if there's
	 * no baseline yet (set by updatePreciseHp on the next ratio read).
	 */
	/**
	 * Tracks the shield pool across the window. Doom's own HP is frozen while shielded, so every splat
	 * here is the shield's - including the larvae, which damage it exploding and heal it arriving.
	 */
	private void applyShieldDamage(NPC npc, Hitsplat hitsplat)
	{
		Integer remaining = doomShielded.get(npc);
		if (remaining == null)
		{
			return;
		}

		int type = hitsplat.getHitsplatType();
		int delta;
		if (type == HitsplatID.HEAL)
		{
			delta = hitsplat.getAmount();
		}
		else if (DAMAGE_HITSPLATS.contains(type))
		{
			delta = -hitsplat.getAmount();
		}
		else
		{
			return;
		}

		int updated = Math.max(0, Math.min(DOOM_SHIELD_HP, remaining + delta));
		doomShielded.put(npc, updated);

		// An empty shield ends the phase, and the charge with it - a tick before the form change does.
		if (updated == 0)
		{
			closeCharge(npc);
			syncSecondaryOverrides();
		}
	}

	/**
	 * Opens and closes a charge window per watched NPC. The value behind the bar is never transmitted, so
	 * every fill here is timed - off the spotanim for Doom, off the spawn for a flare. See CLAUDE.md.
	 */
	private void trackSecondaryBars()
	{
		int tick = client.getTickCount();
		boolean chargeEnabled = config.showNpcChargeBar();
		boolean shielded = false;
		boolean yamaPresent = false;

		// The varbit is a transition flag, not a phase number: it pulses to 1 for the few ticks a
		// transition runs and sits at 0 otherwise, so the edge count is the phase.
		boolean transitioning = client.getVarbitValue(VarbitID.YAMA_TRANSITION_PHASE) == 1;
		if (transitioning && !yamaTransitioning)
		{
			yamaTransitions++;
		}
		yamaTransitioning = transitioning;
		if (!chargeEnabled)
		{
			chargeStart.clear();
		}

		for (NPC npc : client.getTopLevelWorldView().npcs())
		{
			if (npc == null)
			{
				continue;
			}

			shielded |= SHIELDED_NPC_IDS.contains(npc.getId());
			yamaPresent |= npc.getId() == NpcID.YAMA;
			seedFlareHp(npc);
			if (!chargeEnabled)
			{
				continue;
			}

			// No spotanim rides a flare's charge, so first sight opens the window and only despawning
			// closes it - the grace below would drop it on the very next tick.
			if (npc.getId() == NpcID.YAMA_VOIDFLARE)
			{
				chargeStart.putIfAbsent(npc, tick);
				continue;
			}

			if (hasChargeSpotAnim(npc) && !Integer.valueOf(tick).equals(chargeClosedTick.get(npc)))
			{
				// Backdated: a window opened here rather than on the wind-up missed the animation.
				chargeStart.putIfAbsent(npc, tick - 1);
				continue;
			}

			// Not cleared immediately: the wind-up opens the window a tick before the spotanim exists.
			Integer start = chargeStart.get(npc);
			if (start != null && tick - start >= DOOM_CHARGE_GRACE_TICKS)
			{
				chargeStart.remove(npc);
				chargeEndedTick = tick;
			}
		}

		shieldedNpcPresent = shielded;
		if (!yamaPresent)
		{
			yamaTransitions = 0;
			seededFlares.clear();
		}
		syncSecondaryOverrides();
	}

	/**
	 * Seeds a flare's HP on first sight - half in the last phase, full before it. The bar it reports is
	 * not its hitpoints, so without a baseline applyHitsplatDamage() discards the first hit for good.
	 */
	private Integer seedFlareHp(NPC npc)
	{
		if (npc.getId() != NpcID.YAMA_VOIDFLARE || !seededFlares.add(npc))
		{
			return preciseNpcHp.get(npc);
		}

		int maxHp = resolveNpcMaxHp(npc.getId());
		int seeded = yamaTransitions >= YAMA_FINAL_PHASE_TRANSITIONS ? YAMA_FLARE_LATE_HP : maxHp;
		if (seeded <= 0)
		{
			seededFlares.remove(npc);
			return null;
		}

		preciseNpcHp.put(npc, seeded);
		return seeded;
	}

	/**
	 * Ends a charge window. The spotanim behind it outlives its cause by a tick, so the close is stamped
	 * to stop trackSecondaryBars() reopening the window from that leftover on the same tick.
	 */
	/**
	 * Damage restarts the burrowed charge, as it does the shielded one. Driven off the hitsplat because the
	 * burrowed form never sends the 12410 interrupt the shielded one does - it has no other reset signal.
	 * Amount is checked because a 0 is never a miss here: attacks cannot miss Doom while he is charging.
	 */
	private void restartBurrowedCharge(NPC npc, Hitsplat hitsplat)
	{
		if (npc.getId() == NpcID.DOM_BOSS_BURROWED
			&& hitsplat.getAmount() > 0
			&& DAMAGE_HITSPLATS.contains(hitsplat.getHitsplatType())
			&& chargeStart.containsKey(npc))
		{
			chargeStart.put(npc, client.getTickCount());
		}
	}

	private static boolean hasChargeSpotAnim(NPC npc)
	{
		for (int id : DOOM_CHARGE_SPOTANIMS)
		{
			if (npc.hasSpotAnim(id))
			{
				return true;
			}
		}
		return false;
	}

	private void closeCharge(NPC npc)
	{
		chargeClosedTick.put(npc, client.getTickCount());
		if (chargeStart.remove(npc) != null)
		{
			chargeEndedTick = client.getTickCount();
		}
	}

	/**
	 * How full the charge bar is, 0-1, or -1 when nothing is charging. Carries the sub-tick fraction so
	 * it sweeps like the native bar instead of stepping once a tick.
	 */
	double chargeFraction(Actor actor)
	{
		Integer start = chargeStart.get(actor);
		if (start == null)
		{
			return -1;
		}

		double elapsed = client.getTickCount() - start + tickFraction();
		return Math.min(1.0, Math.max(0.0, elapsed / chargeTicks(actor)));
	}

	/** Fill length, which differs per encounter - Doom's beam is far quicker than a flare's. */
	private static int chargeTicks(Actor actor)
	{
		return actor instanceof NPC && ((NPC) actor).getId() == NpcID.YAMA_VOIDFLARE
			? YAMA_FLARE_CHARGE_TICKS : DOOM_CHARGE_TICKS;
	}

	/** Progress through the current tick, 0-1. Clamped, not wrapped like tickProgress() - a bar must not run backwards. */
	private double tickFraction()
	{
		double elapsed = (System.currentTimeMillis() - lastTickTimeMs) / MS_PER_TICK;
		return Math.min(1.0, Math.max(0.0, elapsed));
	}

	/** [remaining, 500] while this actor is Doom's shielded form, else null. */
	int[] doomShieldHp(Actor actor)
	{
		Integer remaining = config.showNpcShieldBar() ? doomShielded.get(actor) : null;
		return remaining == null ? null : new int[]{remaining, DOOM_SHIELD_HP};
	}

	boolean isShieldedNpc(Actor actor)
	{
		return config.showNpcShieldBar() && actor instanceof NPC
			&& SHIELDED_NPC_IDS.contains(((NPC) actor).getId());
	}

	private void applyHitsplatDamage(NPC npc, Hitsplat hitsplat)
	{
		lastHpHitsplatTick.put(npc, client.getTickCount());
		Integer current = preciseNpcHp.get(npc);
		if (current == null)
		{
			// Covers a flare hit on the tick it spawns, before the scene walk reaches it.
			current = seedFlareHp(npc);
		}
		if (current == null || doomShielded.containsKey(npc))
		{
			return;
		}

		int type = hitsplat.getHitsplatType();
		int amount = hitsplat.getAmount();
		int delta;
		if (type == HitsplatID.HEAL)
		{
			delta = amount;
		}
		else if (DAMAGE_HITSPLATS.contains(type))
		{
			delta = -amount;
		}
		else
		{
			return;
		}

		int maxHp = resolveNpcMaxHp(npc.getId());
		int updated = current + delta;
		updated = Math.max(0, maxHp > 0 ? Math.min(updated, maxHp) : updated);
		// The reading arriving with a hit already includes it, so a living one rules out 0 - see CLAUDE.md.
		if (updated == 0 && npc.getHealthRatio() > 0 && !ignoresBarReading(npc))
		{
			updated = 1;
		}
		preciseNpcHp.put(npc, updated);
	}

	/** Ticks a Poison/Venom/Disease tint stays active, matching PoisonPlugin. Burn/Bleed tick far faster. */
	private static final int STATUS_EFFECT_TICKS = 31;

	/** Ticks a Burn hitsplat's tint/icon stays active - short, since Burn applies instantly and fades fast. */
	private static final int BURN_STATUS_TICKS = 8;

	/** Same for Bleed, a notch shorter than Burn by testing - 8 still outlasted the real bleed slightly. */
	private static final int BLEED_STATUS_TICKS = 6;

	/** POISON varp value at and above which the player is envenomed - matches PoisonPlugin's threshold. */
	private static final int VENOM_THRESHOLD = 1_000_000;

	/** Game cycle each bleed debuff ends on - the only signal that reacts to a haemostatic dressing. */
	private static final int[] BLEED_END_VARCS = {VarClientID.BUFF_BLEED_END, VarClientID.BUFF_ZEBAK_BLEED_END};

	enum StatusEffect
	{
		VENOM, POISON, BURN, BLEED, DISEASE, CORRUPTION
	}

	/** Every status effect active for actor; self uses the Poison/Venom/Disease varps, others hitsplat timing. */
	Set<StatusEffect> activeStatusEffects(Actor actor)
	{
		int currentTick = client.getTickCount();
		EnumSet<StatusEffect> active = EnumSet.noneOf(StatusEffect.class);
		Map<StatusEffect, Integer> ticks = statusEffectTicks.getOrDefault(actor, Collections.emptyMap());

		if (actor == client.getLocalPlayer())
		{
			// Exact signals for the local player - preferred over the hitsplat heuristic below.
			// Every cure writes these vars, so any of them ending shows up on the same tick.
			int poison = client.getVarpValue(VarPlayerID.POISON);
			if (poison >= VENOM_THRESHOLD)
			{
				active.add(StatusEffect.VENOM);
			}
			else if (poison > 0)
			{
				active.add(StatusEffect.POISON);
			}

			if (client.getVarpValue(VarPlayerID.DISEASE) > 0)
			{
				active.add(StatusEffect.DISEASE);
			}

			if (isSelfBleeding(ticks, currentTick))
			{
				active.add(StatusEffect.BLEED);
			}
		}
		else if (actor instanceof NPC || actor instanceof Player)
		{
			addIfActive(active, StatusEffect.VENOM, ticks.get(StatusEffect.VENOM), currentTick);
			addIfActive(active, StatusEffect.POISON, ticks.get(StatusEffect.POISON), currentTick);
			addIfActive(active, StatusEffect.DISEASE, ticks.get(StatusEffect.DISEASE), currentTick);
		}
		else
		{
			return active;
		}

		addIfActive(active, StatusEffect.BURN, ticks.get(StatusEffect.BURN), currentTick);
		addIfActive(active, StatusEffect.CORRUPTION, ticks.get(StatusEffect.CORRUPTION), currentTick);
		return active;
	}

	/** Whether the local player is bleeding - the bleed-end varc first, then the hitsplat window. */
	private boolean isSelfBleeding(Map<StatusEffect, Integer> ticks, int currentTick)
	{
		int cycle = client.getGameCycle();
		for (int varc : BLEED_END_VARCS)
		{
			if (client.getVarcIntValue(varc) > cycle)
			{
				bleedEndVarcCounting = true;
				return true;
			}
		}

		// Countdown gone since the last read - the bleed it was timing was cured or ran out.
		if (bleedEndVarcCounting)
		{
			bleedEndVarcCounting = false;
			bleedEndedTick = currentTick;
		}

		Integer lastBleedTick = ticks.get(StatusEffect.BLEED);
		return lastBleedTick != null
			&& lastBleedTick > bleedEndedTick
			&& withinStatusWindow(lastBleedTick, currentTick, BLEED_STATUS_TICKS);
	}

	private static void addIfActive(EnumSet<StatusEffect> active, StatusEffect effect, Integer lastTick, int currentTick)
	{
		int window = effect == StatusEffect.BURN ? BURN_STATUS_TICKS : STATUS_EFFECT_TICKS;
		if (withinStatusWindow(lastTick, currentTick, window))
		{
			active.add(effect);
		}
	}

	private static boolean withinStatusWindow(Integer lastTick, int currentTick, int windowTicks)
	{
		return lastTick != null && currentTick - lastTick <= windowTicks;
	}

	/** Highest-priority active effect for the bar tint - StatusEffect's declaration order is the priority order. */
	private StatusEffect currentStatusEffect(Actor actor)
	{
		Set<StatusEffect> active = activeStatusEffects(actor);
		for (StatusEffect effect : StatusEffect.values())
		{
			if (active.contains(effect))
			{
				return effect;
			}
		}
		return null;
	}

	/**
	 * Status effect colors are fixed, sampled directly from the actual hitsplat sprites - not
	 * configurable. Target and Player profiles keep separate values rather than sharing one.
	 */
	private static final Color TARGET_POISON_COLOR = new Color(0, 176, 0);
	private static final Color TARGET_VENOM_COLOR = new Color(48, 112, 95);
	private static final Color TARGET_BURN_COLOR = new Color(215, 85, 0);
	private static final Color TARGET_DISEASE_COLOR = new Color(207, 149, 9);
	private static final Color TARGET_CORRUPTION_COLOR = new Color(127, 61, 205);
	private static final Color SELF_POISON_COLOR = new Color(0, 145, 0);
	private static final Color SELF_VENOM_COLOR = new Color(48, 112, 95);
	private static final Color SELF_BURN_COLOR = new Color(215, 85, 0);
	private static final Color SELF_BLEED_COLOR = new Color(200, 0, 0);
	private static final Color SELF_DISEASE_COLOR = new Color(207, 149, 9);
	private static final Color SELF_CORRUPTION_COLOR = new Color(127, 61, 205);

	/** Bar fill color for actor's status effect, or null if none. The color profile follows actor type. */
	Color statusEffectColor(Actor actor)
	{
		boolean isPlayer = actor instanceof Player;
		boolean tintEnabled = (isPlayer ? config.selfColorByStatusEffect() : config.targetColorByStatusEffect()).tint();
		if (!tintEnabled)
		{
			return null;
		}

		StatusEffect effect = currentStatusEffect(actor);
		if (effect == null)
		{
			return null;
		}

		switch (effect)
		{
			case VENOM:
				return isPlayer ? SELF_VENOM_COLOR : TARGET_VENOM_COLOR;
			case POISON:
				return isPlayer ? SELF_POISON_COLOR : TARGET_POISON_COLOR;
			case BURN:
				return isPlayer ? SELF_BURN_COLOR : TARGET_BURN_COLOR;
			case BLEED:
				// Local-player-only - see activeStatusEffects.
				return SELF_BLEED_COLOR;
			case DISEASE:
				return isPlayer ? SELF_DISEASE_COLOR : TARGET_DISEASE_COLOR;
			case CORRUPTION:
				return isPlayer ? SELF_CORRUPTION_COLOR : TARGET_CORRUPTION_COLOR;
			default:
				return null;
		}
	}

	/** Live [current, max] HP for actor; self reads the Hitpoints skill, not the combat-only ratio/scale. */
	static int[] readHp(Client client, Actor actor)
	{
		if (actor == client.getLocalPlayer())
		{
			return new int[]{client.getBoostedSkillLevel(Skill.HITPOINTS), client.getRealSkillLevel(Skill.HITPOINTS)};
		}

		int ratio = actor.getHealthRatio();
		int scale = actor.getHealthScale();
		if (ratio >= 0 && scale > 0)
		{
			return new int[]{ratio, scale};
		}
		return null;
	}

	/** Reads the once-per-tick latch, mirroring core's prayersActive - the bar changes only on a tick. */
	boolean isPrayerActive()
	{
		return prayerActive;
	}

	/**
	 * Progress through the current game tick, in radians [0, PI) - drives the Prayer bar's sweeping tick
	 * timer. Matches core PrayerPlugin.getTickProgress() exactly, so the sweep eases identically to core's
	 * own flick indicators: elapsed time modulo 600ms, wrapping rather than clamping if a frame runs late.
	 */
	double tickProgress()
	{
		double elapsedMs = System.currentTimeMillis() - lastTickTimeMs;
		double fraction = (elapsedMs % MS_PER_TICK) / MS_PER_TICK;
		return fraction * Math.PI;
	}

	/** Special attack energy as 0-100 - SA_ENERGY counts in tenths of a percent. */
	int specialAttackEnergy()
	{
		return client.getVarpValue(VarPlayerID.SA_ENERGY) / 10;
	}

	/**
	 * Run energy as a 0-100 percentage. Client.getEnergy() is documented as "1/100th of a percent",
	 * so this divides by 100 - the exact read core's StatusBarsOverlay uses for its own run energy bar.
	 */
	int runEnergy()
	{
		return client.getEnergy() / 100;
	}

	/** Whether a Stamina potion's drain-reduction buff is active - core's own run-bar varbit. */
	boolean isStaminaActive()
	{
		return client.getVarbitValue(VarbitID.STAMINA_ACTIVE) != 0;
	}

	/** Latches lastRunEnergyValue/lastRunEnergyDrainMs whenever run energy actually decreases. */
	private void trackRunEnergyChange()
	{
		int current = runEnergy();
		if (lastRunEnergyValue >= 0 && current < lastRunEnergyValue)
		{
			lastRunEnergyDrainMs = System.currentTimeMillis();
		}
		lastRunEnergyValue = current;
	}

	/** Whether the run bar's timeout has elapsed since energy last drained - decreases only, not regen. */
	boolean isRunEnergyBarTimedOut()
	{
		int timeoutSeconds = config.runEnergyBarTimeout();
		if (timeoutSeconds <= 0)
		{
			return false;
		}
		if (lastRunEnergyDrainMs == Long.MIN_VALUE)
		{
			// Never actually run this session - nothing to justify showing the bar yet.
			return true;
		}
		long elapsedMs = System.currentTimeMillis() - lastRunEnergyDrainMs;
		return elapsedMs >= timeoutSeconds * 1000L;
	}

	/** Raw "is any prayer on right now" sample; isPrayerActive() is what drives the bar. */
	private boolean isAnyPrayerActive()
	{
		for (Prayer prayer : Prayer.values())
		{
			if (client.isPrayerActive(prayer))
			{
				return true;
			}
		}
		return false;
	}

	/** The NPC's elemental weakness, or null. Static per ID - no live client source exists. */
	NpcWeaknessTable.Weakness npcWeakness(NPC npc)
	{
		return NpcWeaknessTable.getWeakness(npc.getId());
	}

	/** Whether npc attacks you on sight: an aggressive type within the 2x-combat-level rule, unless waived. */
	boolean isNpcAggressive(NPC npc)
	{
		Player localPlayer = client.getLocalPlayer();
		int npcLevel = npc.getCombatLevel();
		return localPlayer != null
			&& npcLevel > 0
			&& AggressiveNpcTable.isAggressive(npc.getId())
			&& !(mm2Complete && MM2_TOLERANT_NPC_IDS.contains(npc.getId()))
			&& (localPlayer.getCombatLevel() <= 2 * npcLevel || ignoresLevelRule(npc));
	}

	/** The Wilderness, instances and level_exempt_npcs.csv's monsters skip the 2x-combat-level rule - see CLAUDE.md. */
	private boolean ignoresLevelRule(NPC npc)
	{
		return AggressiveNpcTable.ignoresLevel(npc.getId())
			|| client.getVarbitValue(VarbitID.INSIDE_WILDERNESS) == 1
			|| client.getTopLevelWorldView().isInstance();
	}

	/** True while the local player is any Ironman variant - preferred over the deprecated Client.getAccountType(). */
	private boolean isIronman()
	{
		return client.getVarbitValue(VarbitID.IRONMAN) > 0;
	}

	/** Whether another player's damage has cost npc its exclusive loot (Ironman only). */
	boolean isLootTainted(NPC npc)
	{
		return isIronman() && otherPlayerDamaged.contains(npc)
			&& !LOOTLESS_NPC_IDS.contains(npc.getId())
			&& !isCommunalLootEncounter(npc);
	}

	/** Whether npc is a confirmed Ironman group-loot exemption: raids by location, or the name/ID lists. */
	private boolean isCommunalLootEncounter(NPC npc)
	{
		if (COMMUNAL_LOOT_NPC_IDS.contains(npc.getId()) || GEMSTONE_CRAB_NPC_IDS.contains(npc.getId()))
		{
			return true;
		}
		if (client.getVarbitValue(VarbitID.RAIDS_CLIENT_INDUNGEON) == 1)
		{
			return true;
		}

		int region = localPlayerRegion();
		if (TOB_REGION_IDS.contains(region) || TOA_REGION_IDS.contains(region))
		{
			return true;
		}

		// normalizeNpcName, not removeTags+toLowerCase: NPC names commonly carry U+00A0 non-breaking spaces,
		// which the latter leaves intact, so "Blood<nbsp>Moon" silently missed this set.
		String normalized = normalizeNpcName(npc.getName());
		return normalized != null && COMMUNAL_LOOT_NAMES.contains(normalized);
	}

	private boolean isTrackedType(Actor actor)
	{
		if (actor instanceof NPC)
		{
			// Tracking drives bars, so it takes the stricter attackable test - talking to a guard makes it
			// interact with you. isConfirmedDead too: a corpse mid-animation still has an Attack option, so the
			// onGameTick discovery loops would re-track it the moment evict() removes it.
			NPC npc = (NPC) actor;
			return isTrackedNpc(npc) && isAttackableNpc(npc) && !isDeadNotSettling(npc);
		}
		if (!(actor instanceof Player))
		{
			return false;
		}
		// isConfirmedDead for the same reason as the NPC branch above - a dying player's getInteracting()
		// reference doesn't clear until despawn either.
		return (actor == client.getLocalPlayer() ? config.showForSelf() : config.showForPlayers()).shown()
			&& isTrackedPlayer((Player) actor)
			&& !isDeadNotSettling(actor);
	}

	/** Whether npc is eligible for a bar or a name at all - isAttackableNpc() is the stricter bar-only gate. */
	boolean isTrackedNpc(NPC npc)
	{
		// Widening-only: level 0 but attackable still counts as combat (CoX scaled trash), so nothing
		// that passed before is excluded. A HUD-driven pool counts too, for the level-0 unattackable
		// targets that still have one. CLAUDE.md.
		if (config.onlyShowCombatNpcNames() && npc.getCombatLevel() <= 0 && !isAttackableNpc(npc)
			&& !hudDrivenNpc(npc))
		{
			return false;
		}

		int npcId = npc.getId();
		// Pets never get a bar or a name, independently of every option. Keyed by ID, not name or the
		// client's follower flag: pets share names with attackable NPCs, and the flag catches quest
		// companions - see CLAUDE.md.
		if (HIDDEN_MECHANIC_NPC_IDS.contains(npcId) || PetNpcTable.isPet(npcId))
		{
			return false;
		}

		String name = npc.getName();
		String normalizedName = normalizeNpcName(name);
		return (normalizedName == null || !HIDDEN_MECHANIC_NPC_NAMES.contains(normalizedName))
			&& matchesFilter(name);
	}

	/** Same as isTrackedNpc(), memoized per game tick for the overlay's per-frame "Always Show" pass. */
	boolean isTrackedNpcCached(NPC npc)
	{
		int tick = client.getTickCount();
		if (tick != trackedNpcCacheTick)
		{
			trackedNpcCache.clear();
			trackedNpcCacheTick = tick;
		}

		Boolean cached = trackedNpcCache.get(npc);
		if (cached != null)
		{
			return cached;
		}

		boolean result = isTrackedNpc(npc);
		trackedNpcCache.put(npc, result);
		return result;
	}

	/** The crashed star's bar is a mining-progress readout, so it gets its own colour rather than health's. */
	boolean isShootingStar(NPC npc)
	{
		return npc != null && npc.getId() == SHOOTING_STAR_NPC_ID;
	}

	/** Whether npc can have an HP bar - a live health ratio overrides the Attack-option test outright. */
	boolean isAttackableNpc(NPC npc)
	{
		return npc.getHealthRatio() != -1 || hasAttackOption(npc);
	}

	/**
	 * Whether npc is a HUD-driven mechanic target - the Crondis palms and Het's Seal, which have a real
	 * pool but no Attack option. Identity-based rather than a live nativeHudHp() read, and callers must
	 * not apply isConfirmedDead() to these: they sit at ratio 0 unfilled. CLAUDE.md.
	 */
	boolean hudDrivenNpc(NPC npc)
	{
		String name = npc.getName();
		return name != null && !name.isEmpty() && isInsideToa()
			&& TOA_BOSS_NPC_IDS.contains(npc.getId()) && !hasAttackOption(npc);
	}

	/** Whether name matches the HUD's current subject, either as printed or with its suffix stripped. */
	private boolean hudNameMatches(String name)
	{
		return nativeHudBossName.equalsIgnoreCase(name)
			|| (nativeHudBossBaseName != null && nativeHudBossBaseName.equalsIgnoreCase(name));
	}

	/** Whether npc offers an Attack option - core's own signal. Unknown composition keeps the bar. */
	private static boolean hasAttackOption(NPC npc)
	{
		NPCComposition composition = npc.getTransformedComposition();
		return composition == null
			|| Arrays.stream(composition.getActions()).anyMatch(ATTACK_ACTION::equalsIgnoreCase);
	}

	/** Pure blacklist: empty shows all, any match hides. Comma-separated, case-insensitive, '*' wildcards. */
	private boolean matchesFilter(String npcName)
	{
		String filterStr = config.npcFilter().trim();
		if (filterStr.isEmpty() || npcName == null)
		{
			return true;
		}

		if (!filterStr.equals(cachedFilterString))
		{
			cachedFilterString = filterStr;
			cachedPatterns = compilePatterns(filterStr);
		}

		String nameLower = npcName.toLowerCase(Locale.ROOT);
		for (Pattern pattern : cachedPatterns)
		{
			if (pattern.matcher(nameLower).matches())
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * Pure blacklist for other players, mirroring matchesFilter() for NPCs. Text.standardize() rather
	 * than toLowerCase(): every multi-word RSN carries U+00A0 non-breaking spaces, so a user-typed
	 * "Zezima Two" would never match the raw name. See CLAUDE.md.
	 */
	private boolean matchesPlayerFilter(String playerName)
	{
		String filterStr = config.playerFilter().trim();
		if (filterStr.isEmpty() || playerName == null)
		{
			return true;
		}

		if (!filterStr.equals(cachedPlayerFilterString))
		{
			cachedPlayerFilterString = filterStr;
			cachedPlayerPatterns = compilePatterns(filterStr);
		}

		String standardized = Text.standardize(playerName);
		for (Pattern pattern : cachedPlayerPatterns)
		{
			if (pattern.matcher(standardized).matches())
			{
				return false;
			}
		}
		return true;
	}

	/** Whether player is eligible for a bar, a name, or a redrawn overhead icon. Self is never filtered. */
	boolean isTrackedPlayer(Player player)
	{
		return player == client.getLocalPlayer() || matchesPlayerFilter(player.getName());
	}

	private static List<Pattern> compilePatterns(String filterStr)
	{
		List<Pattern> entries = new ArrayList<>();
		for (String raw : filterStr.split(","))
		{
			String token = raw.trim();
			if (token.endsWith(":n"))
			{
				token = token.substring(0, token.length() - 2).trim();
			}

			if (token.isEmpty())
			{
				continue;
			}

			Pattern pat = Pattern.compile(
				"\\Q" + token.replace("*", "\\E.*\\Q") + "\\E",
				Pattern.CASE_INSENSITIVE);
			entries.add(pat);
		}
		return entries;
	}
}
