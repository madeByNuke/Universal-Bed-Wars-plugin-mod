package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import java.util.*;
import java.util.regex.Pattern;

/** Team chat between players and bots: formatting, parsing the phrases, and delivering them to bots. */
public class BotChat implements Listener {
    public enum Cmd { INC, HELP, COME, GAPPLE, FOLLOW, DEF, DEF_ACK, SPLIT, VOID, TAKE, BUY }
    public enum Pers { TALKATIVE, INFORMATIVE, SILENT, IGNORANT }

    private static final Random RNG = new Random();
    private final main plugin;
    public BotChat(main plugin) { this.plugin = plugin; }

    // ---- look of the message: "[BLUE] Name: message" ----
    private static final ChatColor NAME_COLOR = ChatColor.GRAY, MSG_COLOR = ChatColor.WHITE;

    private static final String COL = "(blue|red|green|yellow|aqua|white|pink|gray|grey)";
    private static final Pattern P_INC = Pattern.compile("^((inc|incoming)( (from )?" + COL + ")?|" + COL + " (inc|incoming))$");
    private static final Pattern P_GAPPLE = Pattern.compile("^((give )?gapple( plz| pls| please)?|im low)$");
    private static final Pattern P_DEF = Pattern.compile("^(def bed|defend( the)? bed|defend|def)$");
    private static final Pattern P_ACK = Pattern.compile("^(ill|i will) (def|defend)( the bed| bed)?$");   // "I'll def" / "I'll defend"
    private static final Pattern P_BUY = Pattern.compile("^(get|buy|save for|save up for|upgrade|purchase|go for) ((the|team|our) )*"
            + "(prot|protection|reinforced armor|sharp|sharpness|sharpened swords?|haste|maniac miner|forge|heal|healing|heal pool)( upgrade)?( plz| pls| please)?$");

    public static Pers roll() {
        int r = RNG.nextInt(100);
        return r < 30 ? Pers.TALKATIVE : r < 65 ? Pers.INFORMATIVE : r < 85 ? Pers.SILENT : Pers.IGNORANT;
    }

    /** Does a bot with this chat personality follow this message? (rolled once per message) */
    public static boolean obeys(Pers p, Cmd c) {
        int r = RNG.nextInt(100);
        switch (p) {
            case TALKATIVE:   return true;
            case INFORMATIVE: return r < 75;
            case SILENT:      return (c == Cmd.INC || c == Cmd.VOID) ? r < 70 : r < 12;
            default:          return false;
        }
    }

    private static String norm(String raw) {
        return raw.toLowerCase().replace("'", "").replace("\u2019", "")
                .replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    public static Cmd parse(String raw) {
        if (raw == null) return null;
        String s = norm(raw);
        if (P_INC.matcher(s).matches()) return Cmd.INC;                 // inc / Inc / INC / inc blue / inc from blue / blue inc
        if (s.equals("help")) return Cmd.HELP;
        if (s.equals("come")) return Cmd.COME;
        if (P_GAPPLE.matcher(s).matches()) return Cmd.GAPPLE;          // give gapple plz / gapple plz / gapple / im low
        if (s.equals("follow me")) return Cmd.FOLLOW;
        if (P_ACK.matcher(s).matches() || P_DEF.matcher(s).matches()) return Cmd.DEF;   // def bed / defend the bed / I'll def / I'll defend
        if (s.equals("split")) return Cmd.SPLIT;
        if (s.equals("void")) return Cmd.VOID;
        if (s.equals("take") || s.equals("take this") || s.equals("take it")) return Cmd.TAKE;
        if (P_BUY.matcher(s).matches()) return Cmd.BUY;
        return null;
    }

    /** "get prot" / "buy sharpness" ... -> "prot", "sharp", "haste", "forge", "heal" (null if none). */
    public static String upgradeOf(String raw) {
        if (raw == null) return null;
        String s = norm(raw);
        if (s.contains("prot") || s.contains("reinforced")) return "prot";
        if (s.contains("sharp")) return "sharp";
        if (s.contains("haste") || s.contains("maniac")) return "haste";
        if (s.contains("forge")) return "forge";
        if (s.contains("heal")) return "heal";
        return null;
    }

    /** Generic feedback after a player's command: yes = accepted, no = refused / can't. */
    public static String replyText(Cmd c, boolean yes) {
        String[] a;
        if (yes) {
            switch (c) {
                case INC:    a = new String[]{"omw", "on my way", "coming", "ok"}; break;
                case HELP: case COME: case TAKE: a = new String[]{"on my way", "ok", "coming", "omw"}; break;
                case GAPPLE: a = new String[]{"ok", "here you go", "sure"}; break;
                case FOLLOW: a = new String[]{"ok", "following", "k"}; break;
                case DEF:    a = new String[]{"ok", "on it", "k"}; break;
                case VOID:   a = new String[]{"ok", "k", "jumping"}; break;
                case BUY:    a = new String[]{"ok", "saving up", "k"}; break;
                default:     a = new String[]{"ok", "k", "sure"};
            }
        } else {
            switch (c) {
                case VOID:   a = new String[]{"cant sorry", "cant", "lol", "haha"}; break;
                case GAPPLE: a = new String[]{"no gapples", "dont have any", "cant"}; break;
                default:     a = new String[]{"no", "cant", "busy", "nah"};
            }
        }
        return a[RNG.nextInt(a.length)];
    }

    // ---- what bots say (a different variant each time) ----
    private static final Map<String, Integer> lastVar = new HashMap<String, Integer>();
    public static String text(TeamBot tb, Cmd c, String teamKey) {
        List<String> v = new ArrayList<String>();
        BotTeam t = BotTeam.of(teamKey);
        switch (c) {
            case INC:
                v.add("INC"); v.add("inc"); v.add("Inc");
                if (t != null) { String n = t.display.toLowerCase(); v.add("inc " + n); v.add("inc from " + n); v.add(n + " inc"); }
                break;
            case HELP:   v.add("help"); break;
            case COME:   v.add("come"); break;
            case GAPPLE: v.add("give gapple plz"); v.add("gapple plz"); v.add("im low"); break;
            case FOLLOW: v.add("follow me"); break;
            case DEF:    v.add("def bed"); v.add("defend the bed"); v.add("I'll def"); v.add("I'll defend"); break;
            case DEF_ACK: v.add("I'll def"); v.add("I'll defend"); break;
            case VOID: v.add("void"); break;
            default:     v.add("Split"); v.add("split");
        }
        String k = tb.botName() + c;
        Integer last = lastVar.get(k);
        int i = RNG.nextInt(v.size());
        if (v.size() > 1 && last != null && i == last) i = (i + 1 + RNG.nextInt(v.size() - 1)) % v.size();
        lastVar.put(k, i);
        return v.get(i);
    }

    // ---- delivery ----
    public static void say(TeamBot tb, String text) {
        deliver(tb.team, tb.botName(), text, tb.bot(), tb);
    }

    /** Shows the message to the team (players) and lets the team's bots react. */
    public static void deliver(BotTeam team, String name, String text, Entity from, TeamBot senderBot) {
        String line = team.chat + "[" + team.display.toUpperCase() + "] " + NAME_COLOR + name + NAME_COLOR + ": " + MSG_COLOR + text;
        for (Player p : Bukkit.getOnlinePlayers()) if (Game.teamOf(p) == team) p.sendMessage(line);
        if (senderBot != null && P_ACK.matcher(norm(text)).matches()) return;   // a bot's own "I'll def" is an announcement, not an order for its teammate bot
        Cmd c = parse(text);
        if (c == null) return;
        if (senderBot != null && c == Cmd.VOID) return;      // bots ask the PLAYER to void; other bots must not follow that
        for (TeamBot tb : BotManager.all())
            if (tb.team == team && tb != senderBot) tb.hear(c, from, senderBot, text);
    }

    // ---- players: "inc", "help", ... typed normally, or ".anything", "pc anything", "/pc anything", "/pchat anything" ----
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        final Player p = e.getPlayer();
        String m = e.getMessage().trim();
        boolean prefixed = false;
        if (m.startsWith(".")) { prefixed = true; m = m.substring(1).trim(); }
        else if (m.toLowerCase().startsWith("pc ")) { prefixed = true; m = m.substring(3).trim(); }
        if (m.isEmpty() || Game.teamOf(p) == null) return;
        if (!prefixed && parse(m) == null) return;          // ordinary chat is left alone
        e.setCancelled(true);
        final String text = m;
        Bukkit.getScheduler().runTask(plugin, new Runnable() {
            @Override public void run() {
                BotTeam t = Game.teamOf(p);
                if (t != null) deliver(t, p.getName(), text, p, null);
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        String bare = e.getMessage().replaceFirst("^/\\s*", "").trim();       // "/ chat" and "/chat" both work
        String lb = bare.toLowerCase();
        if (lb.equals("chat") || lb.equals("chat commands") || lb.equals("chatcommands")) { e.setCancelled(true); showChatCommands(p); return; }
        if (lb.equals("persona all") || lb.equals("personality all") || lb.equals("personalities all")) { e.setCancelled(true); showPersonas(p, true); return; }
        if (lb.equals("persona") || lb.equals("personality") || lb.equals("personalities")) { e.setCancelled(true); showPersonas(p, false); return; }
        String body = null;
        if (lb.startsWith("pchat ")) body = bare.substring(6).trim();
        else if (lb.startsWith("pc ")) body = bare.substring(3).trim();
        if (body == null) return;
        e.setCancelled(true);
        BotTeam t = Game.teamOf(p);
        if (t == null) { p.sendMessage(ChatColor.RED + "You are not on a team."); return; }
        if (!body.isEmpty()) deliver(t, p.getName(), body, p, null);
    }

    // ---------------- /chat : every phrase the bots understand (click = send) ----------------
    private static final String[][] HELP = {
            {"inc|Inc|inc <c>|inc from <c>|<c> inc", "An enemy is attacking your bed: the bot comes home and defends."},
            {"help", "Backup! The bot comes to you and fights beside you."},
            {"come", "The bot walks over to where you are."},
            {"give gapple plz|gapple plz|im low", "The bot gives you half of its golden apples."},
            {"follow me", "The bot follows you for 30 s (attack a bed or player together)."},
            {"def bed|defend the bed|I'll def|I'll defend", "The bot goes home and defends the bed."},
            {"split", "The bot waits 2 blocks from the generator so you share its drops."},
            {"void", "Bed emergency: the bot banks its diamonds/emeralds, then respawns at base to defend (not if it has no bed)."},
            {"take|take this", "The bot comes to pick up the items you throw at it (only if it is 15+ blocks away)."},
            {"get prot|buy prot|get sharp|buy sharp|buy sharpness|get haste|get forge|get heal", "The bot saves its diamonds for that team upgrade and buys it."},
    };

    private static TextComponent click(String shown, String cmd, String hover) {
        TextComponent t = new TextComponent(shown);
        t.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd));
        t.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new BaseComponent[]{ new TextComponent(hover) }));
        return t;
    }

    private static void showChatCommands(Player p) {
        BotTeam mine = Game.teamOf(p);
        String sample = (mine != null && mine.key.equals("red")) ? "blue" : "red";
        p.sendMessage("");
        p.sendMessage(ChatColor.GOLD + "" + ChatColor.BOLD + "BOT CHAT COMMANDS " + ChatColor.GRAY + "- click a phrase to send it to your team");
        for (String[] h : HELP) {
            TextComponent line = new TextComponent(ChatColor.YELLOW + "\u25B8 ");
            String[] vs = h[0].split("\\|");
            for (int i = 0; i < vs.length; i++) {
                String v = vs[i].replace("<c>", sample);
                line.addExtra(click(ChatColor.GREEN + v, "/pchat " + v, ChatColor.GRAY + "Click to send: " + ChatColor.WHITE + v));
                if (i < vs.length - 1) line.addExtra(new TextComponent(ChatColor.DARK_GRAY + " | "));
            }
            line.addExtra(new TextComponent(ChatColor.GRAY + "  " + h[1]));
            p.spigot().sendMessage(line);
        }
        p.sendMessage(ChatColor.GRAY + "Any other team message: start with " + ChatColor.WHITE + "." + ChatColor.GRAY + " or use "
                + ChatColor.WHITE + "/pc <message>" + ChatColor.GRAY + ".");
    }

    // ---------------- /persona ----------------
    private static String cap(String s) { return s.charAt(0) + s.substring(1).toLowerCase(); }

    private static void showPersonas(Player p, boolean all) {
        BotTeam mine = Game.teamOf(p);
        List<TeamBot> list = new ArrayList<TeamBot>();
        if (!all && mine != null) for (TeamBot tb : BotManager.all()) if (tb.team == mine && tb.isAlive()) list.add(tb);
        boolean everyone = all || mine == null || list.isEmpty();          // solo (no team bots): list every bot
        if (everyone) { list.clear(); for (TeamBot tb : BotManager.all()) if (tb.isAlive()) list.add(tb); }
        p.sendMessage("");
        TextComponent head = new TextComponent(ChatColor.GOLD + "" + ChatColor.BOLD + (everyone ? "ALL BOT PERSONALITIES" : "YOUR BOT PERSONALITIES")
                + (everyone ? "" : ChatColor.GRAY + " (click to see every bot)"));
        if (!everyone) {
            head.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/persona all"));
            head.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new BaseComponent[]{ new TextComponent(ChatColor.GRAY + "Show all bots") }));
        }
        p.spigot().sendMessage(head);
        for (TeamBot tb : list) {
            TextComponent line = new TextComponent(tb.team.chat + tb.botName() + ChatColor.GRAY + " - " + ChatColor.WHITE + cap(tb.pers.name())
                    + ChatColor.GRAY + " (fighting)  " + ChatColor.WHITE + cap(tb.chatPers.name()) + ChatColor.GRAY + " (chat)");
            if (!everyone) line.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/persona all"));
            p.spigot().sendMessage(line);
        }
    }
}