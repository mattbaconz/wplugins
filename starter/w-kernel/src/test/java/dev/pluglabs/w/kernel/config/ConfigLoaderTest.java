package dev.pluglabs.w.kernel.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;
import dev.pluglabs.w.kernel.KernelConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConfigLoaderTest {

  enum Mode { FAST, SAFE_MODE }

  record Limits(@Range(min = 1, max = 64) int maxClaims, double tax) {}

  record Sample(
      @Doc("Turns the feature on.") boolean enabled,
      String prefix,
      Mode mode,
      Limits limits,
      List<String> worlds,
      Map<String, Integer> caps) {}

  record Reward(String item, int amount) {}

  record Rewards(List<Reward> rewards) {}

  record Bounds(int low, int high) {
    Bounds {
      if (low > high) throw new IllegalArgumentException("low must not be above high");
    }
  }

  static final Sample DEFAULTS = new Sample(
      true, "<gray>[W]</gray> \"hi\" # not a comment", Mode.SAFE_MODE, new Limits(8, 0.5),
      List.of("world", "world_nether"), Map.of("hopper", 32));

  static ConfigLoader.Result<Sample> load(String yaml) {
    return ConfigLoader.load("config.yml", yaml, DEFAULTS);
  }

  static Problem only(ConfigLoader.Result<?> result) {
    assertEquals(1, result.problems().size(), result.problems()::toString);
    return result.problems().get(0);
  }

  static String messageOf(String yaml) {
    Problem p = only(load(yaml));
    return p.path() + " " + p.message();
  }

  @Test
  void emptyFileIsTheDefaults() {
    ConfigLoader.Result<Sample> r = load("");
    assertTrue(r.ok());
    assertEquals(DEFAULTS, r.value());
    assertEquals(List.of(), r.problems());
  }

  @Test
  void missingKeysKeepTheirDefaults() {
    ConfigLoader.Result<Sample> r = load("enabled: false\nlimits:\n  tax: 1.5\n");
    assertEquals(List.of(), r.problems());
    assertFalse(r.value().enabled());
    assertEquals(new Limits(8, 1.5), r.value().limits());
    assertEquals(DEFAULTS.worlds(), r.value().worlds());
  }

  @Test
  void unknownKeyIsAWarningWithAFix() {
    ConfigLoader.Result<Sample> r = load("enabeld: false\n");
    assertTrue(r.ok());
    assertEquals(DEFAULTS, r.value());
    assertEquals("config.yml:1:1: warning: enabeld is not a setting here and is ignored (did you mean enabled?)",
        only(r).toString());
  }

  @Test
  void camelCaseKeySuggestsKebabCase() {
    Problem p = only(load("limits:\n  maxClaims: 4\n"));
    assertEquals("limits.maxClaims", p.path());
    assertEquals(2, p.line());
    assertEquals(3, p.column());
    assertEquals("did you mean max-claims?", p.hint());
  }

  @Test
  void farOffKeyListsTheValidKeys() {
    assertEquals("valid keys: max-claims, tax", only(load("limits:\n  zzz: 1\n")).hint());
  }

  @Test
  void typeErrorHasItsPositionAndKeepsTheDefaults() {
    ConfigLoader.Result<Sample> r = load("enabled: false\nlimits:\n  max-claims: lots\n");
    assertFalse(r.ok());
    assertEquals(DEFAULTS, r.value());
    assertEquals("config.yml:3:15: error: limits.max-claims must be a whole number, got \"lots\"", only(r).toString());
  }

  @Test
  void rangeIsChecked() {
    assertEquals("limits.max-claims must be between 1 and 64, got 100", messageOf("limits:\n  max-claims: 100\n"));
    assertEquals("limits.tax must be a number, got \"NaN\"", messageOf("limits:\n  tax: NaN\n"));
  }

  @Test
  void enumsAreKebabCase() {
    assertEquals(Mode.FAST, load("mode: fast").value().mode());
    assertEquals(Mode.SAFE_MODE, load("mode: safe-mode").value().mode());
    Problem p = only(load("mode: fats"));
    assertEquals("must be one of fast, safe-mode, got \"fats\"", p.message());
    assertEquals("did you mean fast?", p.hint());
  }

  @Test
  void booleansAreTrueOrFalse() {
    assertEquals("enabled must be true or false, got \"yes\"", messageOf("enabled: yes"));
  }

  @Test
  void emptyValues() {
    Problem p = only(load("prefix:\n"));
    assertEquals("is empty", p.message());
    assertTrue(p.hint().contains("\"\""), p.hint());
    assertEquals("", load("prefix: \"\"").value().prefix());
  }

  @Test
  void yamlSyntaxErrorHasAPosition() {
    Problem p = only(load("enabled: true\nworlds: [world\n"));
    assertTrue(p.isError());
    assertTrue(p.line() >= 2, p::toString);
    assertTrue(p.message().startsWith("is not valid YAML"), p::toString);
  }

  @Test
  void wrongShapes() {
    assertEquals("limits must be a section of settings", messageOf("limits: 5"));
    assertEquals("worlds must be a list", messageOf("worlds: world"));
    assertEquals("enabled must be a single value, not a list", messageOf("enabled: [true]"));
  }

  @Test
  void duplicateKey() {
    Problem p = only(load("enabled: true\nenabled: false\n"));
    assertEquals(2, p.line());
    assertEquals("is set twice", p.message());
  }

  @Test
  void listsAndMapsKeepTheirOrder() {
    ConfigLoader.Result<Sample> r = load("worlds: [a, b]\ncaps:\n  piston: 4\n  hopper: 8\n");
    assertEquals(List.of("a", "b"), r.value().worlds());
    assertEquals(List.of("piston", "hopper"), List.copyOf(r.value().caps().keySet()));
  }

  @Test
  void errorsInsideCollectionsHavePaths() {
    assertEquals("caps.hopper must be a whole number, got \"many\"", messageOf("caps:\n  hopper: many\n"));
    assertEquals("worlds[1] must be a single value, not a section", messageOf("worlds:\n  - a\n  - b: c\n"));
  }

  @Test
  void recordsInListsNeedEveryKey() {
    ConfigLoader.Result<Rewards> r =
        ConfigLoader.load("rewards.yml", "rewards:\n  - item: diamond\n", new Rewards(List.of()));
    Problem p = only(r);
    assertEquals("rewards[0].amount is missing", p.path() + " " + p.message());
  }

  @Test
  void compactConstructorCanRejectACombination() {
    ConfigLoader.Result<Bounds> r = ConfigLoader.load("bounds.yml", "low: 5\nhigh: 1\n", new Bounds(0, 10));
    assertFalse(r.ok());
    assertEquals("low must not be above high", only(r).message());
  }

  @Test
  void defaultsRoundTrip() {
    String yaml = ConfigWriter.defaultsYaml(DEFAULTS, "config.schema.json");
    assertTrue(yaml.startsWith("# yaml-language-server: $schema=config.schema.json\n"), yaml);
    assertTrue(yaml.contains("# Turns the feature on.\nenabled: true\n"), yaml);
    ConfigLoader.Result<Sample> r = load(yaml);
    assertEquals(List.of(), r.problems());
    assertEquals(DEFAULTS, r.value());

    Rewards rewards = new Rewards(List.of(new Reward("diamond", 2), new Reward("emerald \"x\"", 3)));
    String rewardsYaml = ConfigWriter.defaultsYaml(rewards, "rewards.schema.json");
    assertEquals(rewards, ConfigLoader.load("rewards.yml", rewardsYaml, new Rewards(List.of())).value(), rewardsYaml);

    String kernel = ConfigWriter.defaultsYaml(KernelConfig.DEFAULTS, "config.schema.json");
    assertTrue(kernel.contains("\ndebug-guard: off\n"), kernel);
    assertEquals(List.of(), ConfigLoader.load("config.yml", kernel, KernelConfig.DEFAULTS).problems());
  }

  @Test
  void schema() {
    JsonObject s = JsonParser.parseString(ConfigWriter.schemaJson(DEFAULTS, "config.yml")).getAsJsonObject();
    assertEquals("https://json-schema.org/draft/2020-12/schema", s.get("$schema").getAsString());
    assertEquals("config.yml", s.get("title").getAsString());
    assertFalse(s.get("additionalProperties").getAsBoolean());
    JsonObject p = s.getAsJsonObject("properties");
    assertEquals("Turns the feature on.", p.getAsJsonObject("enabled").get("description").getAsString());
    assertEquals("[\"fast\",\"safe-mode\"]", p.getAsJsonObject("mode").get("enum").toString());
    assertEquals("safe-mode", p.getAsJsonObject("mode").get("default").getAsString());
    JsonObject maxClaims = p.getAsJsonObject("limits").getAsJsonObject("properties").getAsJsonObject("max-claims");
    assertEquals("integer", maxClaims.get("type").getAsString());
    assertEquals("1", maxClaims.get("minimum").toString());
    assertEquals("64", maxClaims.get("maximum").toString());
    assertEquals(8, maxClaims.get("default").getAsInt());
    assertEquals("[\"world\",\"world_nether\"]", p.getAsJsonObject("worlds").get("default").toString());
    assertEquals("integer", p.getAsJsonObject("caps").getAsJsonObject("additionalProperties").get("type").getAsString());

    JsonObject rewards = JsonParser.parseString(ConfigWriter.schemaJson(new Rewards(List.of()), "rewards.yml"))
        .getAsJsonObject().getAsJsonObject("properties").getAsJsonObject("rewards").getAsJsonObject("items");
    assertEquals("[\"item\",\"amount\"]", rewards.get("required").toString());
  }
}
