package fr.renblood.npcshopkeeper.command;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import fr.renblood.npcshopkeeper.Npcshopkeeper;
import fr.renblood.npcshopkeeper.entity.TradeNpcEntity;
import fr.renblood.npcshopkeeper.manager.npc.GlobalNpcSpawnManager;
import fr.renblood.npcshopkeeper.manager.npc.NpcEntityIndex;
import fr.renblood.npcshopkeeper.services.WorkshopServer;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import java.util.Comparator;

public final class StudioInspector {
    private StudioInspector() {}

    private static void hint(CommandSourceStack src, String label, String command) {
        src.sendSuccess(() -> Component.literal("› " + label).withStyle(s -> s.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))), false);
    }

    public static int inspect(CommandSourceStack src) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var p = src.getPlayerOrException();
        var eye = p.getEyePosition();
        var end = eye.add(p.getLookAngle().scale(12));
        var n = p.level().getEntitiesOfClass(TradeNpcEntity.class, p.getBoundingBox().inflate(12)).stream()
                .filter(e -> p.hasLineOfSight(e) && e.getBoundingBox().inflate(.25).clip(eye,end).isPresent())
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(p))).orElse(null);
        if (n == null) {
            src.sendFailure(Component.literal("Vise un PNJ visible à moins de 12 blocs."));
            return 0;
        }
        var tag = n.getPersistentData();
        String spawn = tag.getString("ApiNpcSpawnId");
        String shop = WorkshopServer.shopId(n);
        String source = !spawn.isBlank() ? "Profil " + tag.getString("ApiNpcType") + " · " + tag.getString("ApiNpcId")
                : n.isCaptain() ? "Capitaine · " + n.getPortName() : n.isInnCustomer() ? "Client d’auberge"
                : !shop.isBlank() ? "Marchand permanent" : "Population locale";
        src.sendSuccess(() -> Component.literal(n.getNpcName() + "  /  " + source).withStyle(ChatFormatting.GOLD),false);
        src.sendSuccess(() -> Component.literal(n.level().dimension().location() + " · " + n.blockPosition().toShortString()),false);
        if (!shop.isBlank()) src.sendSuccess(() -> Component.literal("Boutique " + shop + " · Maj + clic droit"),false);
        if (!spawn.isBlank()) {
            long sync = GlobalNpcSpawnManager.getLastSyncAt();
            src.sendSuccess(() -> Component.literal("Apparition " + spawn + " · dernière synchro globale " +
                    (sync <= 0 ? "inconnue" : "il y a " + Math.max(0,(System.currentTimeMillis()-sync)/1000) + " s")),false);
            src.sendSuccess(() -> Component.literal("Lore · " + (tag.contains("StudioLore") ? tag.getString("StudioLore") : "non renseigné")
                    + "   Quêtes · " + (tag.getString("StudioQuests").isBlank() ? "aucune connue" : tag.getString("StudioQuests"))),false);
            hint(src,"Vérifier cette apparition", "/ns npc info " + spawn);
            if (!tag.getBoolean("ApiIsShopkeeper")) {
                hint(src,"Déplacer ici","/ns npc tp " + spawn);
                hint(src,"Désactiver cette apparition seulement","/ns npc delete " + spawn);
            }
            src.sendSuccess(() -> Component.literal("Profil et lore conservés. Archivage du profil dans le répertoire web."),false);
        } else {
            for (var road : Npcshopkeeper.COMMERCIAL_ROADS) {
                if (road.getNpcEntities().stream().anyMatch(e -> e.getUUID().equals(n.getUUID())))
                    hint(src, "Route " + road.getName() + " · une route active peut recréer un PNJ",
                            "/ns road status " + StringArgumentType.escapeIfRequired(road.getName()));
            }
            hint(src,"Identité locale et services","/ns npc info " + n.getStringUUID());
        }
        return 1;
    }

    // Public, read-only bridge used by Coins on the server thread.
    public static String probe(MinecraftServer server, JsonObject request) {
        String kind = request.get("kind").getAsString();
        String id = request.get("id").getAsString();
        if (kind.equals("route") || kind.equals("menu")) {
            for (var r : Npcshopkeeper.COMMERCIAL_ROADS) {
                if (!(id.equalsIgnoreCase(r.getId()) || id.equalsIgnoreCase(r.getName()))) continue;
                if (kind.equals("menu") && !r.isInnMenuRoute()) return "error|Route incompatible avec une auberge";
                if (r.getPositions().isEmpty()) return "error|Aucun point défini";
                if (r.getMinTimer() > r.getMaxTimer()) return "error|Délais de la route inversés";
                long count = r.getPositions().stream().filter(pos -> server.overworld().hasChunkAt(pos)).count();
                return (count == 0 ? "unloaded|" : "ok|") + r.getName() + " · " + count + "/" + r.getPositions().size()
                        + " points chargés · " + (r.isInnMenuRoute() ? "auberge" : "commerce") + " · " + r.getNpcEntities().size() + " PNJ";
            }
            return "error|Route introuvable";
        }
        if (kind.equals("shop")) {
            for (var n : NpcEntityIndex.all())
                if (n.level().getServer()==server && !n.isRemoved() && id.equals(WorkshopServer.shopId(n)))
                    return "ok|Comptoir visible en " + n.blockPosition().toShortString();
            return "unknown|Comptoir non observé. Approche-toi du vendeur.";
        }
        boolean loaded = false;
        for (var raw : request.getAsJsonArray("spawns")) {
            var s = raw.getAsJsonObject();
            for (var level : server.getAllLevels()) {
                if (!level.dimension().location().toString().equals(s.get("world").getAsString())) continue;
                var pos = net.minecraft.core.BlockPos.containing(s.get("x").getAsDouble(),s.get("y").getAsDouble(),s.get("z").getAsDouble());
                if (!level.hasChunkAt(pos)) continue;
                loaded = true;
                var npc = NpcEntityIndex.getBySpawnId(s.get("spawn_id").getAsString());
                if (npc == null || npc.isRemoved() || npc.level()!=level || !npc.blockPosition().equals(pos)) continue;
                if (!id.equals(npc.getPersistentData().getString("ApiNpcId"))) continue;
                if (!request.get("shop").getAsString().equals(WorkshopServer.shopId(npc))) return "error|Catalogue lié en attente de synchronisation";
                return "ok|" + npc.getNpcName() + " · " + pos.toShortString();
            }
        }
        return loaded ? "error|Zone chargée, apparition absente ou déplacée" : "unloaded|Zone non chargée ou autre dimension";
    }
}
