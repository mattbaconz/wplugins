package dev.pluglabs.w.kernel.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.renderer.TranslatableComponentRenderer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.Translator;
import org.junit.jupiter.api.Test;

class ThemeConfigTest {

  private static final ThemeConfig THEME = ThemeConfig.DEFAULTS;

  @Test
  void tagsBecomeTheThemesColoursAndTheModulesPrefix() {
    assertEquals("<gradient:#ffe066:#ffb13d><b>Economy</b></gradient> <dark_gray>»</dark_gray> "
            + "<color:#cfd6e0>You have <color:#ffffff>5 coins</color>.",
        THEME.expand("<prefix><text>You have <value>5 coins</value>.", "w-economy"));
    assertEquals("<color:#7be38a>ok</color> <color:#ff6b6b>no</color> <color:#ffc44d>wait</color> <color:#8b95a5>hint</color>",
        THEME.expand("<good>ok</good> <bad>no</bad> <warn>wait</warn> <muted>hint</muted>", "w-claims"));
    assertEquals("plain", THEME.expand("plain", "w-claims"));
  }

  @Test
  void anUnlistedModuleKeepsItsNameAndTheKernelsColours() {
    ThemeConfig owner = new ThemeConfig("gray", "dark_gray", "white", "green", "red", "yellow", "[{module}] ",
        Map.of("w-kernel", new ThemeConfig.ModuleStyle("W", "#000000", "#111111")), Map.of());
    assertEquals("[w-stacks] <gradient:#000000:#111111>x</gradient>", owner.expand("<prefix><brand>x</brand>", "w-stacks"));
    // A module left out of the owner's file keeps its default style.
    assertEquals("[Rules] ", owner.expand("<prefix>", "w-rules"));
  }

  @Test
  void badColoursAndSoundKeysAreRefused() {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> new ThemeConfig("grey", "gray", "white", "green", "red", "yellow", "", Map.of(), Map.of()));
    assertEquals("text: grey is not a colour; write #rrggbb or a name like gold", e.getMessage());
    assertThrows(IllegalArgumentException.class, () -> new ThemeConfig.SoundSettings("Not A Key", 1, 1));
    new ThemeConfig.SoundSettings("", 0, 1);
  }

  /** Click values are literal, so lang files keep arguments out of them; hover text is MiniMessage with arguments. */
  @Test
  void clickValuesAreLiteralAndHoverTextTakesArguments() {
    Map<String, String> en = new java.util.HashMap<>(Map.of(
        "w-test.ask", "<prefix><click:run_command:'/tpaccept <player>'><hover:show_text:'<good>Accept <player>'><good>[Accept]</good></hover></click>"));
    en.replaceAll((k, v) -> THEME.expand(v, "w-essentials"));
    Translator store = Messages.store("w-test", Map.of(Locale.US, en));
    Component out = TranslatableComponentRenderer.usingTranslationSource(store)
        .render(Component.translatable("w-test.ask", Argument.string("player", "Bob")), Locale.US);
    assertEquals("Essentials » [Accept]", PlainTextComponentSerializer.plainText().serialize(out));
    ClickEvent click = find(out, ClickEvent.class);
    HoverEvent<?> hover = find(out, HoverEvent.class);
    assertEquals("/tpaccept <player>", ((ClickEvent.Payload.Text) click.payload()).value());
    assertEquals("Accept Bob", PlainTextComponentSerializer.plainText().serialize((Component) hover.value()));
  }

  @SuppressWarnings("unchecked")
  private static <T> T find(Component c, Class<T> type) {
    Object e = type == ClickEvent.class ? c.clickEvent() : c.hoverEvent();
    if (e != null) return (T) e;
    for (Component child : c.children()) {
      T found = find(child, type);
      if (found != null) return found;
    }
    return null;
  }
}
