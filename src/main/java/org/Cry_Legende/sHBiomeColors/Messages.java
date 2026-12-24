package org.Cry_Legende.sHBiomeColors;

import org.Cry_Legende.socle.FichierConfig;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;

/**
 * Textes de messages.yml, complété des textes nouveaux du jar ; une clé absente prend la valeur du jar.
 */
final class Messages {

    private final JavaPlugin plugin;
    private volatile YamlConfiguration yaml = new YamlConfiguration();

    Messages(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private YamlConfiguration jar() {
        YamlConfiguration jar = new YamlConfiguration();
        try (InputStream in = plugin.getResource("messages.yml")) {
            if (in != null) {
                jar.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.SEVERE, "messages.yml du jar illisible : " + e.getMessage());
        }
        return jar;
    }

    /** Lit messages.yml en mode strict et remplace les textes en mémoire d'un bloc. */
    void load() throws IOException, InvalidConfigurationException {
        yaml = FichierConfig.charger(plugin, "messages.yml");
    }

    /** Textes du jar seulement, quand messages.yml est illisible au démarrage. */
    void useJar() {
        yaml = jar();
    }

    /** Texte brut (codes &) ; la clé elle-même si elle est inconnue. */
    String get(String key) {
        String text = yaml.getString(key);
        return text != null ? text : key;
    }
}
