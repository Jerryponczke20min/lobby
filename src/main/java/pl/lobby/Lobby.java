package pl.lobby;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.EulerAngle;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

public final class Lobby extends JavaPlugin implements Listener {

    private static final List<String> ANIMACJE = List.of("brak", "machanie", "taniec", "patrzenie");

    private static final class Menu implements InventoryHolder {
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    private File plik;
    private YamlConfiguration dane;
    private NamespacedKey npcKey, kompasKey;
    private final Map<UUID, Location[]> pozycje = new HashMap<>();
    private final Set<UUID> npce = new HashSet<>(); // załadowane NPC do animacji
    private int tick;

    @Override
    public void onEnable() {
        plik = new File(getDataFolder(), "data.yml");
        dane = YamlConfiguration.loadConfiguration(plik);
        npcKey = new NamespacedKey(this, "npc");       // wartość = animacja
        kompasKey = new NamespacedKey(this, "kompas");
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::co2ticki, 2L, 2L);
    }

    private void zapisz() {
        try { dane.save(plik); }
        catch (IOException e) { getLogger().severe("Nie można zapisać data.yml: " + e.getMessage()); }
    }

    private static Component txt(String s, TextColor kolor) {
        return Component.text(s, kolor).decoration(TextDecoration.ITALIC, false);
    }

    private static void msg(CommandSender s, String tekst, NamedTextColor kolor) { s.sendMessage(Component.text(tekst, kolor)); }

    // ---------- komendy ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) { msg(s, "Tylko w grze.", NamedTextColor.RED); return true; }
        switch (cmd.getName()) {
            case "ustaw" -> {
                String co = a.length == 1 ? a[0].toLowerCase(Locale.ROOT) : "";
                Block b = p.getTargetBlockExact(8);
                if ((!co.equals("spawn") && !co.equals("lifesteal")) || b == null) {
                    msg(p, "Popatrz na blok i wpisz /ustaw spawn albo /ustaw lifesteal", NamedTextColor.RED);
                    return true;
                }
                Location loc = b.getLocation().add(0.5, 1, 0.5);
                loc.setYaw(p.getLocation().getYaw());
                dane.set(co, loc);
                zapisz();
                msg(p, "Ustawiono " + co + ".", NamedTextColor.GREEN);
            }
            case "pozycja" -> {
                int n = a.length == 1 && a[0].equals("1") ? 0 : a.length == 1 && a[0].equals("2") ? 1 : -1;
                if (n < 0) { msg(p, "Użycie: /pozycja 1 albo /pozycja 2", NamedTextColor.RED); return true; }
                Block b = p.getTargetBlockExact(50);
                Location loc = b != null ? b.getLocation() : p.getLocation().getBlock().getLocation();
                pozycje.computeIfAbsent(p.getUniqueId(), k -> new Location[2])[n] = loc;
                msg(p, "Pozycja " + (n + 1) + ": " + loc.getBlockX() + " " + loc.getBlockY() + " " + loc.getBlockZ(),
                        NamedTextColor.GREEN);
            }
            case "npc" -> npc(p, a);
            default -> { }
        }
        return true;
    }

    /** /stworz lobby przechwytujemy tutaj, bo /stworz należy też do pluginu Hologramy. */
    @EventHandler
    public void onStworz(PlayerCommandPreprocessEvent e) {
        String m = e.getMessage().trim().toLowerCase(Locale.ROOT);
        if (!m.equals("/stworz lobby") && !m.equals("/stwórz lobby")) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (!p.hasPermission("lobby.admin")) return;
        Location[] l = pozycje.get(p.getUniqueId());
        if (l == null || l[0] == null || l[1] == null || !l[0].getWorld().equals(l[1].getWorld())) {
            msg(p, "Najpierw /pozycja 1 i /pozycja 2 w tym samym świecie.", NamedTextColor.RED);
            return;
        }
        int x1 = Math.min(l[0].getBlockX(), l[1].getBlockX()), x2 = Math.max(l[0].getBlockX(), l[1].getBlockX());
        int z1 = Math.min(l[0].getBlockZ(), l[1].getBlockZ()), z2 = Math.max(l[0].getBlockZ(), l[1].getBlockZ());
        dane.set("lobby.swiat", l[0].getWorld().getName());
        dane.set("lobby.x1", x1);
        dane.set("lobby.x2", x2);
        dane.set("lobby.z1", z1);
        dane.set("lobby.z2", z2);
        zapisz();
        msg(p, "Stworzono lobby " + (x2 - x1 + 1) + " x " + (z2 - z1 + 1) + " (cała wysokość).", NamedTextColor.GREEN);
        // zielone iskierki po obwodzie
        double y = p.getLocation().getY() + 1;
        for (int x = x1; x <= x2 + 1; x++)
            for (int z : new int[]{z1, z2 + 1}) p.spawnParticle(Particle.HAPPY_VILLAGER, x, y, z, 3);
        for (int z = z1; z <= z2 + 1; z++)
            for (int x : new int[]{x1, x2 + 1}) p.spawnParticle(Particle.HAPPY_VILLAGER, x, y, z, 3);
    }

    private boolean wLobby(Location l) {
        int x = l.getBlockX(), z = l.getBlockZ();
        return l.getWorld().getName().equals(dane.getString("lobby.swiat"))
                && x >= dane.getInt("lobby.x1") && x <= dane.getInt("lobby.x2")
                && z >= dane.getInt("lobby.z1") && z <= dane.getInt("lobby.z2");
    }

    private void teleport(Player p, String cel) {
        Location loc = dane.getLocation(cel);
        if (loc == null) { msg(p, "Ten tryb będzie dostępny wkrótce!", NamedTextColor.YELLOW); return; }
        p.teleport(loc);
        p.playSound(loc, Sound.ENTITY_ENDERMAN_TELEPORT, 0.8f, 1.2f);
    }

    // ---------- NPC ----------

    private void npc(Player p, String[] a) {
        String co = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "";
        if (co.equals("stworz") && a.length > 1) {
            String nazwa = String.join(" ", Arrays.copyOfRange(a, 1, a.length));
            ArmorStand stand = p.getWorld().spawn(p.getLocation(), ArmorStand.class, s -> {
                s.setArms(true);
                s.setBasePlate(false);
                s.setInvulnerable(true);
                s.setGravity(false);
                s.customName(Component.text(nazwa, NamedTextColor.GOLD, TextDecoration.BOLD));
                s.setCustomNameVisible(true);
                s.getPersistentDataContainer().set(npcKey, PersistentDataType.STRING, "brak");
                s.getEquipment().setHelmet(new ItemStack(Material.PLAYER_HEAD));
                s.getEquipment().setChestplate(skora(Material.LEATHER_CHESTPLATE));
                s.getEquipment().setLeggings(skora(Material.LEATHER_LEGGINGS));
                s.getEquipment().setBoots(skora(Material.LEATHER_BOOTS));
            });
            npce.add(stand.getUniqueId());
            skin(p, stand, p.getName());
            msg(p, "Stworzono NPC. Popatrz na niego: /npc skin <nick>, /npc animacja <typ>", NamedTextColor.GREEN);
            return;
        }
        Entity cel = p.getTargetEntity(6);
        if (co.equals("podepnij") && cel != null) { // np. NPC z pluginu Citizens (pełny skin)
            List<String> lista = dane.getStringList("podpiete");
            boolean bylo = lista.remove(cel.getUniqueId().toString());
            if (!bylo) lista.add(cel.getUniqueId().toString());
            dane.set("podpiete", lista);
            zapisz();
            msg(p, bylo ? "Odpięto teleport." : "Kliknięcie w tę postać teleportuje na spawn.", NamedTextColor.GREEN);
            return;
        }
        if (cel instanceof ArmorStand stand && stand.getPersistentDataContainer().has(npcKey)) {
            if (co.equals("usun")) { stand.remove(); msg(p, "Usunięto NPC.", NamedTextColor.GREEN); return; }
            if (co.equals("skin") && a.length == 2) { skin(p, stand, a[1]); return; }
            if (co.equals("animacja") && a.length == 2 && ANIMACJE.contains(a[1].toLowerCase(Locale.ROOT))) {
                stand.getPersistentDataContainer().set(npcKey, PersistentDataType.STRING, a[1].toLowerCase(Locale.ROOT));
                poza(stand, 0, 0, 0);
                msg(p, "Ustawiono animację.", NamedTextColor.GREEN);
                return;
            }
        }
        msg(p, "/npc stworz <nazwa>  (stawia tam, gdzie stoisz)", NamedTextColor.YELLOW);
        msg(p, "Patrząc na NPC: /npc skin <nick> | animacja <" + String.join("|", ANIMACJE) + "> | usun | podepnij",
                NamedTextColor.YELLOW);
    }

    private static ItemStack skora(Material typ) {
        ItemStack item = new ItemStack(typ);
        LeatherArmorMeta m = (LeatherArmorMeta) item.getItemMeta();
        m.setColor(Color.fromRGB(0x8B1E3F));
        item.setItemMeta(m);
        return item;
    }

    /** Pobiera skin z Mojang (działa też na serwerze bez premium) i zakłada jako głowę. */
    private void skin(Player p, ArmorStand stand, String nick) {
        if (!nick.matches("[A-Za-z0-9_]{1,16}")) { msg(p, "Zły nick.", NamedTextColor.RED); return; }
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                String id = json("https://api.mojang.com/users/profiles/minecraft/" + nick).get("id").getAsString();
                String textures = json("https://sessionserver.mojang.com/session/minecraft/profile/" + id)
                        .getAsJsonArray("properties").get(0).getAsJsonObject().get("value").getAsString();
                Bukkit.getScheduler().runTask(this, () -> {
                    PlayerProfile profile = Bukkit.createProfile(UUID.randomUUID(), "npc");
                    profile.setProperty(new ProfileProperty("textures", textures));
                    ItemStack head = new ItemStack(Material.PLAYER_HEAD);
                    SkullMeta m = (SkullMeta) head.getItemMeta();
                    m.setPlayerProfile(profile);
                    head.setItemMeta(m);
                    stand.getEquipment().setHelmet(head);
                    msg(p, "Ustawiono skin " + nick, NamedTextColor.GREEN);
                });
            } catch (Exception e) {
                Bukkit.getScheduler().runTask(this, () -> msg(p, "Nie udało się pobrać skina " + nick, NamedTextColor.RED));
            }
        });
    }

    private static JsonObject json(String url) throws Exception {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).build();
        return JsonParser.parseString(http.send(req, HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject();
    }

    private static EulerAngle kat(double x, double y, double z) {
        return new EulerAngle(Math.toRadians(x), Math.toRadians(y), Math.toRadians(z));
    }

    private static void poza(ArmorStand s, double machanie, double taniec, double glowa) {
        s.setRightArmPose(kat(-10, 0, 10 + machanie));
        s.setLeftArmPose(kat(-10, 0, -10 - taniec));
        s.setBodyPose(kat(0, taniec / 5, 0));
        s.setHeadPose(kat(0, 0, glowa));
    }

    private void co2ticki() {
        tick += 2;
        for (UUID id : npce) {
            if (!(Bukkit.getEntity(id) instanceof ArmorStand s)) continue;
            String anim = s.getPersistentDataContainer().get(npcKey, PersistentDataType.STRING);
            double fala = Math.sin(tick / 4.0);
            if ("machanie".equals(anim)) poza(s, 130 + fala * 25, 0, 0);
            else if ("taniec".equals(anim)) poza(s, 90 + fala * 60, 90 - fala * 60, fala * 15);
            else if ("patrzenie".equals(anim)) {
                Player blisko = null;
                for (Player p : s.getWorld().getPlayers())
                    if (p.getLocation().distanceSquared(s.getLocation()) < 64) { blisko = p; break; }
                if (blisko == null) continue;
                Location od = s.getLocation();
                od.setDirection(blisko.getLocation().toVector().subtract(od.toVector()));
                s.setRotation(od.getYaw(), 0);
            }
        }
        if (tick % 20 == 0) {
            // NPC ładują się razem z chunkami, więc szukamy ich co sekundę
            for (World w : Bukkit.getWorlds())
                for (ArmorStand s : w.getEntitiesByClass(ArmorStand.class))
                    if (s.getPersistentDataContainer().has(npcKey)) npce.add(s.getUniqueId());
            Bukkit.getOnlinePlayers().forEach(this::kompas);
        }
    }

    private boolean npcTeleport(Player p, Entity e) {
        boolean npc = e instanceof ArmorStand && e.getPersistentDataContainer().has(npcKey);
        if (!npc && !dane.getStringList("podpiete").contains(e.getUniqueId().toString())) return false;
        teleport(p, "spawn");
        return true;
    }

    @EventHandler
    public void onClickNpc(PlayerInteractEntityEvent e) {
        if (e.getHand() == EquipmentSlot.HAND && npcTeleport(e.getPlayer(), e.getRightClicked())) e.setCancelled(true);
    }

    @EventHandler
    public void onClickNpcAt(PlayerInteractAtEntityEvent e) {
        if (e.getHand() == EquipmentSlot.HAND && npcTeleport(e.getPlayer(), e.getRightClicked())) e.setCancelled(true);
    }

    @EventHandler
    public void onHitNpc(PrePlayerAttackEntityEvent e) {
        if (npcTeleport(e.getPlayer(), e.getAttacked())) e.setCancelled(true);
    }

    @EventHandler
    public void onArmor(PlayerArmorStandManipulateEvent e) {
        if (e.getRightClicked().getPersistentDataContainer().has(npcKey)) e.setCancelled(true);
    }

    // ---------- kompas i wybór trybu ----------

    private boolean jestKompasem(ItemStack i) {
        return i != null && i.hasItemMeta() && i.getItemMeta().getPersistentDataContainer().has(kompasKey);
    }

    /** W lobby gracz ma kompas, poza lobby go traci. */
    private void kompas(Player p) {
        boolean lobby = wLobby(p.getLocation());
        boolean ma = false;
        ItemStack[] all = p.getInventory().getContents();
        for (int i = 0; i < all.length; i++) {
            if (!jestKompasem(all[i])) continue;
            if (!lobby || ma) p.getInventory().setItem(i, null);
            ma = true;
        }
        if (!lobby || ma || jestKompasem(p.getItemOnCursor())) return;
        ItemStack item = ikona(Material.COMPASS, "kompas", txt("✦ Wybór trybu ✦", TextColor.color(0xFFC83D)),
                txt("Kliknij, aby wybrać tryb", NamedTextColor.GRAY));
        ItemMeta m = item.getItemMeta();
        m.getPersistentDataContainer().set(kompasKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(m);
        if (p.getInventory().getItem(4) == null) p.getInventory().setItem(4, item);
        else p.getInventory().addItem(item);
    }

    private static ItemStack ikona(Material typ, String model, Component nazwa, Component... opis) {
        ItemStack item = new ItemStack(typ);
        ItemMeta m = item.getItemMeta();
        m.displayName(nazwa);
        m.lore(List.of(opis));
        if (model != null) m.setItemModel(new NamespacedKey("bosy", model));
        item.setItemMeta(m);
        return item;
    }

    private void menu(Player p) {
        Menu menu = new Menu();
        menu.inv = Bukkit.createInventory(menu, 27, Component.text("✦ Wybierz tryb ✦", TextColor.color(0x8B1E3F), TextDecoration.BOLD));
        for (int i = 0; i < 27; i++) {
            boolean ramka = i < 9 || i > 17 || i % 9 == 0 || i % 9 == 8;
            ItemStack pane = new ItemStack(ramka ? Material.RED_STAINED_GLASS_PANE : Material.BLACK_STAINED_GLASS_PANE);
            ItemMeta m = pane.getItemMeta();
            m.setHideTooltip(true);
            pane.setItemMeta(m);
            menu.inv.setItem(i, pane);
        }
        menu.inv.setItem(13, ikona(Material.RED_DYE, "lifesteal", txt("❤ LIFE STEAL ❤", TextColor.color(0xFF3B4E)),
                txt("Zabijaj i zabieraj serca!", NamedTextColor.GRAY),
                Component.empty(),
                txt("▶ Kliknij, aby dołączyć", NamedTextColor.GREEN)));
        p.openInventory(menu.inv);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1.2f);
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() == Action.PHYSICAL || !jestKompasem(e.getItem())) return;
        e.setCancelled(true);
        menu(e.getPlayer());
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) {
            e.setCancelled(true);
            if (e.getRawSlot() == 13 && e.getWhoClicked() instanceof Player p)
                Bukkit.getScheduler().runTask(this, () -> { p.closeInventory(); teleport(p, "lifesteal"); });
            return;
        }
        ItemStack hotbar = e.getHotbarButton() >= 0 ? e.getWhoClicked().getInventory().getItem(e.getHotbarButton()) : null;
        if (jestKompasem(e.getCurrentItem()) || jestKompasem(hotbar)) e.setCancelled(true);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu || jestKompasem(e.getOldCursor())) e.setCancelled(true);
    }

    @EventHandler public void onDrop(PlayerDropItemEvent e) { if (jestKompasem(e.getItemDrop().getItemStack())) e.setCancelled(true); }

    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { if (jestKompasem(e.getOffHandItem())) e.setCancelled(true); }

    @EventHandler public void onDeath(PlayerDeathEvent e) { e.getDrops().removeIf(this::jestKompasem); }

    // ---------- ochrona lobby ----------

    private boolean chroniony(Player p, Location l) {
        return wLobby(l) && !(p.getGameMode() == GameMode.CREATIVE && p.hasPermission("lobby.admin"));
    }

    @EventHandler public void onBreak(BlockBreakEvent e) { if (chroniony(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true); }

    @EventHandler public void onPlace(BlockPlaceEvent e) { if (chroniony(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true); }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && wLobby(p.getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (wLobby(e.getEntity().getLocation())) e.setCancelled(true);
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] a) {
        if (!s.hasPermission("lobby.admin")) return List.of();
        if (cmd.getName().equals("ustaw")) return List.of("spawn", "lifesteal");
        if (cmd.getName().equals("pozycja")) return List.of("1", "2");
        if (a.length == 1) return List.of("stworz", "skin", "animacja", "usun", "podepnij");
        if (a.length == 2 && a[0].equalsIgnoreCase("animacja")) return ANIMACJE;
        return List.of();
    }
}
