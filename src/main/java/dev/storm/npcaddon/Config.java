package dev.storm.npcaddon;

import net.minecraftforge.common.ForgeConfigSpec;

/** config/npcaddon-common.toml */
public final class Config {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue UNLIMITED_SIEGE_AMMO;

    public static final ForgeConfigSpec.IntValue BLOCKS_PER_GOLD;

    public static final ForgeConfigSpec.ConfigValue<String> LLM_API_KEY;
    public static final ForgeConfigSpec.ConfigValue<String> LLM_MODEL;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.push("siege");
        UNLIMITED_SIEGE_AMMO = b
            .comment("NPC crews of Ancient Warfare siege weapons never run out of ammo.",
                "When false, the weapon only fires ammo loaded into it, and uses it up.")
            .define("unlimitedAmmo", true);
        b.pop();
        b.push("building");
        BLOCKS_PER_GOLD = b
            .comment("How many blocks NPC builders place for one gold ingot.")
            .defineInRange("blocksPerGold", 20, 1, 1000);
        b.pop();
        b.push("llm");
        LLM_API_KEY = b
            .comment("Claude API key for the \"Describe it\" building design (operators only). Every request is billed",
                "to this key. Keep this file private. Empty: the ANTHROPIC_API_KEY environment variable is used.")
            .define("apiKey", "");
        LLM_MODEL = b
            .comment("The model that designs, e.g. claude-opus-5-5, claude-sonnet-5-5 or claude-haiku-5-5.")
            .define("model", "claude-opus-5-5");
        b.pop();
        SPEC = b.build();
    }

    private Config() {}
}
