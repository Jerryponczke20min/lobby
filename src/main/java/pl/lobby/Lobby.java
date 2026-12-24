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
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityPickupItemEvent;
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
import net.kyori.adventure.title.Title;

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
    private NamespacedKey npcKey, kompasKey, schowekKey, trybKey;
    private final Map<UUID, Location[]> pozycje = new HashMap<>();
    private final Set<UUID> npce = new HashSet<>(); // załadowane NPC do animacji
    private int tick;

    @Override
    public void onEnable() {
        plik = new File(getDataFolder(), "data.yml");
        dane = YamlConfiguration.loadConfiguration(plik);
        npcKey = new NamespacedKey(this, "npc");       // wartość = animacja
        kompasKey = new NamespacedKey(this, "kompas");
        schowekKey = new NamespacedKey(this, "schowek"); // rzeczy schowane na czas lobby
        trybKey = new NamespacedKey(this, "tryb");
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::co2ticki, 2L, 2L);
    }

    @Override
    public void onDisable() {
        Bukkit.getOnlinePlayers().forEach(this::oddaj);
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
                if (!List.of("spawn", "lifesteal", "lobby").contains(co) || b == null) {
                    msg(p, "Popatrz na blok i wpisz /ustaw spawn, lifesteal albo lobby", NamedTextColor.RED);
                    return true;
                }
                Location loc = b.getLocation().add(0.5, 1, 0.5);
                loc.setYaw(p.getLocation().getYaw());
                dane.set(co.equals("lobby") ? "lobby_punkt" : co, loc);
                zapisz();
                msg(p, "Ustawiono " + co + ".", NamedTextColor.GREEN);
            }
            case "usun" -> {
                String co = a.length == 1 ? a[0].toLowerCase(Locale.ROOT) : "";
                if (!List.of("lobby", "spawn", "lifesteal").contains(co)) {
                    msg(p, "Użycie: /usun lobby, spawn albo lifesteal", NamedTextColor.RED);
                    return true;
                }
                dane.set(co, null);
                if (co.equals("lobby")) dane.set("lobby_punkt", null);
                zapisz();
                msg(p, "Usunięto " + co + ".", NamedTextColor.GREEN);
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
        if (!m.matches("/(stworz|stwórz) lobby( \\d{1,3})?")) return;
        String[] slowa = m.split(" ");
        int wysokosc = slowa.length == 3 ? Integer.parseInt(slowa[2]) : 5;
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
        // od dolnej pozycji do kilku kratek nad górną, żeby przelot wysoko się nie liczył
        int y1 = Math.min(l[0].getBlockY(), l[1].getBlockY()) - 2;
        int y2 = Math.max(l[0].getBlockY(), l[1].getBlockY()) + wysokosc;
        dane.set("lobby.y1", y1);
        dane.set("lobby.y2", y2);
        zapisz();
        msg(p, "Stworzono lobby " + (x2 - x1 + 1) + " x " + (z2 - z1 + 1) + ", " + wysokosc + " kratek w górę.", NamedTextColor.GREEN);
        // zielone iskierki po obwodzie
        double y = p.getLocation().getY() + 1;
        for (int x = x1; x <= x2 + 1; x++)
            for (int z : new int[]{z1, z2 + 1}) p.spawnParticle(Particle.HAPPY_VILLAGER, x, y, z, 3);
        for (int z = z1; z <= z2 + 1; z++)
            for (int x : new int[]{x1, x2 + 1}) p.spawnParticle(Particle.HAPPY_VILLAGER, x, y, z, 3);
    }

    private boolean wLobby(Location l) {
        int x = l.getBlockX(), z = l.getBlockZ();
        int y = l.getBlockY();
        return l.getWorld().getName().equals(dane.getString("lobby.swiat"))
                && dane.contains("lobby.y1") && y >= dane.getInt("lobby.y1") && y <= dane.getInt("lobby.y2")
                && x >= dane.getInt("lobby.x1") && x <= dane.getInt("lobby.x2")
                && z >= dane.getInt("lobby.z1") && z <= dane.getInt("lobby.z2");
    }

    private String tryb(Player p) {
        return p.getPersistentDataContainer().getOrDefault(trybKey, PersistentDataType.STRING, "spawn");
    }

    private NamespacedKey ostatnia(String tryb) { return new NamespacedKey(this, "ostatnia_" + tryb); }

    /** Zapamiętuje, gdzie gracz był w aktualnym trybie (poza lobby). */
    private void zapamietaj(Player p, Location l) {
        if (wLobby(l) || p.isDead()) return;
        p.getPersistentDataContainer().set(ostatnia(tryb(p)), PersistentDataType.STRING,
                l.getWorld().getName() + ";" + l.getX() + ";" + l.getY() + ";" + l.getZ() + ";" + l.getYaw() + ";" + l.getPitch());
    }

    private Location wczytaj(Player p, String tryb) {
        String v = p.getPersistentDataContainer().get(ostatnia(tryb), PersistentDataType.STRING);
        if (v == null) return null;
        String[] a = v.split(";");
        World w = Bukkit.getWorld(a[0]);
        if (w == null) return null;
        Location l = new Location(w, Double.parseDouble(a[1]), Double.parseDouble(a[2]), Double.parseDouble(a[3]),
                Float.parseFloat(a[4]), Float.parseFloat(a[5]));
        return wLobby(l) ? null : l;
    }

    /** Z lobby wracasz tam, gdzie byłeś ostatnio; za pierwszym razem na ustawiony punkt. */
    private void teleport(Player p, String cel) {
        Location loc = dane.getLocation(cel);
        if (loc != null && wLobby(p.getLocation())) {
            Location ostatnie = wczytaj(p, cel);
            if (ostatnie != null) loc = ostatnie;
        }
        if (loc == null) { msg(p, "Ten tryb będzie dostępny wkrótce!", NamedTextColor.YELLOW); return; }
        p.getPersistentDataContainer().set(trybKey, PersistentDataType.STRING, cel);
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
            Bukkit.getOnlinePlayers().forEach(this::ekwipunek);
        }
    }

    private boolean npcTeleport(Player p, Entity e) {
        boolean npc = e instanceof ArmorStand && e.getPersistentDataContainer().has(npcKey);
        if (!npc && !dane.getStringList("podpiete").contains(e.getUniqueId().toString())) return false;
        sprawdz(p, () -> teleport(p, "spawn"));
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

    // ---------- weryfikacja (anty-bot) ----------

    private static final class Proba {
        final List<String> zadania; final Runnable potem;
        int krok; float startYaw; double przeszedl;
        Proba(List<String> zadania, Runnable potem) { this.zadania = zadania; this.potem = potem; }
    }

    private final Map<UUID, Proba> proby = new HashMap<>();
    private final Set<UUID> sprawdzeni = new HashSet<>(); // do wyjścia z serwera

    /** Raz na wejście: trzy losowe ruchy kamerą i kilka kroków, potem wykonuje akcję. */
    private void sprawdz(Player p, Runnable potem) {
        if (sprawdzeni.contains(p.getUniqueId())) { potem.run(); return; }
        if (proby.containsKey(p.getUniqueId())) { pokazZadanie(p); return; }
        List<String> zadania = new ArrayList<>(List.of("lewo", "prawo", "gora", "dol"));
        Collections.shuffle(zadania);
        zadania.remove(0);
        zadania.add("idz");
        Proba proba = new Proba(zadania, potem);
        proba.startYaw = p.getLocation().getYaw();
        proby.put(p.getUniqueId(), proba);
        msg(p, "Weryfikacja: wykonaj polecenia z ekranu.", NamedTextColor.YELLOW);
        pokazZadanie(p);
    }

    private void pokazZadanie(Player p) {
        Proba proba = proby.get(p.getUniqueId());
        if (proba == null) return;
        String tekst = switch (proba.zadania.get(proba.krok)) {
            case "lewo" -> "← Obróć kamerę w lewo";
            case "prawo" -> "Obróć kamerę w prawo →";
            case "gora" -> "↑ Spójrz w górę";
            case "dol" -> "↓ Spójrz w dół";
            default -> "Przejdź kilka kroków";
        };
        p.showTitle(Title.title(
                Component.text("Weryfikacja " + (proba.krok + 1) + "/" + proba.zadania.size(), NamedTextColor.GOLD),
                Component.text(tekst, NamedTextColor.YELLOW),
                Title.Times.times(Duration.ZERO, Duration.ofSeconds(15), Duration.ZERO)));
    }

    @EventHandler
    public void onWeryfikacja(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Proba proba = proby.get(p.getUniqueId());
        if (proba == null) return;
        Location od = e.getFrom(), dokad = e.getTo();
        float obrot = ((dokad.getYaw() - proba.startYaw) % 360 + 540) % 360 - 180; // od -180 do 180
        boolean gotowe = switch (proba.zadania.get(proba.krok)) {
            case "lewo" -> obrot < -50;
            case "prawo" -> obrot > 50;
            case "gora" -> dokad.getPitch() < -45;
            case "dol" -> dokad.getPitch() > 45;
            default -> (proba.przeszedl += Math.hypot(dokad.getX() - od.getX(), dokad.getZ() - od.getZ())) >= 3;
        };
        if (!gotowe) return;
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);
        proba.startYaw = dokad.getYaw();
        if (++proba.krok < proba.zadania.size()) { pokazZadanie(p); return; }
        proby.remove(p.getUniqueId());
        sprawdzeni.add(p.getUniqueId());
        p.clearTitle();
        msg(p, "Zweryfikowano!", NamedTextColor.GREEN);
        Bukkit.getScheduler().runTask(this, () -> { if (p.isOnline()) proba.potem.run(); });
    }

    // ---------- kompas i wybór trybu ----------

    private boolean jestKompasem(ItemStack i) {
        return i != null && i.hasItemMeta() && i.getItemMeta().getPersistentDataContainer().has(kompasKey);
    }

    /** W lobby tylko kompas, poza lobby własne rzeczy. */
    private void ekwipunek(Player p) {
        if (p.isDead()) return;
        if (chroniony(p, p.getLocation())) schowaj(p);
        else oddaj(p);
    }

    /**
     * Schowek leży w danych gracza, więc zapisuje się razem z ekwipunkiem.
     * Rzeczy, które trafią do gracza w lobby (np. czek), też do niego idą.
     */
    private void schowaj(Player p) {
        var pdc = p.getPersistentDataContainer();
        ItemStack[] teraz = p.getInventory().getContents();
        byte[] zapisane = pdc.get(schowekKey, PersistentDataType.BYTE_ARRAY);
        List<ItemStack> schowek = new ArrayList<>();
        boolean zmiana = zapisane == null;
        if (zapisane == null) {
            for (ItemStack i : teraz) schowek.add(i == null || jestKompasem(i) ? ItemStack.empty() : i);
        } else {
            schowek.addAll(Arrays.asList(ItemStack.deserializeItemsFromBytes(zapisane)));
            for (ItemStack i : teraz)
                if (i != null && !i.getType().isAir() && !jestKompasem(i)) { schowek.add(i); zmiana = true; }
        }
        if (zmiana) pdc.set(schowekKey, PersistentDataType.BYTE_ARRAY,
                ItemStack.serializeItemsAsBytes(schowek.toArray(new ItemStack[0])));
        for (int i = 0; i < teraz.length; i++) {
            boolean kompasNaMiejscu = i == 4 && jestKompasem(teraz[i]) && teraz[i].getType() == Material.PAPER;
            if (teraz[i] != null && !kompasNaMiejscu) p.getInventory().setItem(i, null);
        }
        if (p.getInventory().getItem(4) == null) p.getInventory().setItem(4, kompas());
    }

    private void oddaj(Player p) {
        var pdc = p.getPersistentDataContainer();
        byte[] zapisane = pdc.get(schowekKey, PersistentDataType.BYTE_ARRAY);
        List<ItemStack> nowe = new ArrayList<>();
        ItemStack[] teraz = p.getInventory().getContents();
        for (int i = 0; i < teraz.length; i++) {
            if (jestKompasem(teraz[i])) p.getInventory().setItem(i, null);
            else if (teraz[i] != null) nowe.add(teraz[i]);
        }
        if (zapisane == null) return;
        ItemStack[] schowek = ItemStack.deserializeItemsFromBytes(zapisane);
        p.getInventory().clear();
        int sloty = p.getInventory().getContents().length;
        p.getInventory().setContents(Arrays.copyOf(schowek, sloty));
        for (int i = sloty; i < schowek.length; i++) nowe.add(schowek[i]);
        pdc.remove(schowekKey);
        for (ItemStack item : nowe) {
            if (item.getType().isAir()) continue;
            p.getInventory().addItem(item).values()
                    .forEach(reszta -> p.getWorld().dropItem(p.getLocation(), reszta));
        }
    }

    private ItemStack kompas() {
        ItemStack item = ikona(Material.PAPER, "kompas", // nie COMPASS: WorldEdit teleportuje nim operatorów
                txt("✦ Wybór trybu ✦", TextColor.color(0xFFC83D)),
                txt("Kliknij, aby wybrać tryb", NamedTextColor.GRAY));
        ItemMeta m = item.getItemMeta();
        m.setMaxStackSize(1);
        m.getPersistentDataContainer().set(kompasKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(m);
        return item;
    }

    private void zaChwile(Player p) {
        Bukkit.getScheduler().runTask(this, () -> { if (p.isOnline()) ekwipunek(p); });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(this, () -> {
            if (!p.isOnline()) return;
            Location lobby = dane.getLocation("lobby_punkt");
            if (lobby != null && !wLobby(p.getLocation())) {
                zapamietaj(p, p.getLocation());
                p.teleport(lobby);
            }
            ekwipunek(p);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        zapamietaj(e.getPlayer(), e.getPlayer().getLocation());
        proby.remove(e.getPlayer().getUniqueId());
        sprawdzeni.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (!wLobby(e.getFrom()) && wLobby(e.getTo())) zapamietaj(e.getPlayer(), e.getFrom());
        zaChwile(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWalk(PlayerMoveEvent e) {
        boolean bylo = wLobby(e.getFrom()), jest = wLobby(e.getTo());
        if (bylo == jest) return;
        if (jest) zapamietaj(e.getPlayer(), e.getFrom());
        zaChwile(e.getPlayer());
    }

    @EventHandler public void onRespawn(PlayerRespawnEvent e) { zaChwile(e.getPlayer()); }

    @EventHandler public void onGameMode(PlayerGameModeChangeEvent e) { zaChwile(e.getPlayer()); }

    @EventHandler
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && chroniony(p, p.getLocation())) e.setCancelled(true);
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
        sprawdz(e.getPlayer(), () -> menu(e.getPlayer()));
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

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        e.getDrops().removeIf(this::jestKompasem);
        // po śmierci nie wracamy na stare miejsce
        e.getEntity().getPersistentDataContainer().remove(ostatnia(tryb(e.getEntity())));
    }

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
        if (cmd.getName().equals("ustaw")) return List.of("spawn", "lifesteal", "lobby");
        if (cmd.getName().equals("pozycja")) return List.of("1", "2");
        if (cmd.getName().equals("usun")) return List.of("lobby", "spawn", "lifesteal");
        if (a.length == 1) return List.of("stworz", "skin", "animacja", "usun", "podepnij");
        if (a.length == 2 && a[0].equalsIgnoreCase("animacja")) return ANIMACJE;
        return List.of();
    }
}
