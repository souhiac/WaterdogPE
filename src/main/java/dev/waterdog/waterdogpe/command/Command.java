/*
 * Copyright 2022 WaterdogTEAM
 * Licensed under the GNU General Public License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.waterdog.waterdogpe.command;

import dev.waterdog.waterdogpe.utils.config.PlayerLanguage;
import lombok.Getter;
import org.cloudburstmc.protocol.bedrock.data.command.*;

import java.util.*;

/**
 * Base class for proxy commands
 */
public abstract class Command {

    /**
     * The name of the command
     */
    @Getter
    private final String name;

    /**
     * The command settings assigned to it
     */
    @Getter
    private final CommandSettings settings;

    private CommandData commandData;

    public Command(String name) {
        this(name, CommandSettings.empty());
    }

    public Command(String name, CommandSettings settings) {
        this.name = name;
        this.settings = settings;
    }

    public abstract boolean onExecute(CommandSender sender, String alias, String[] args);

    public String getDescriptionFor(CommandSender sender) {
        return this.display(sender, this.settings.getDescriptionKey(), this.settings.getDescription(), this.getDescription());
    }

    public String getUsageFor(CommandSender sender) {
        return this.display(sender, this.settings.getUsageKey(), this.settings.getUsageMessage(), this.getUsageMessage());
    }

    public String getPermissionMessageFor(CommandSender sender) {
        return this.display(sender, this.settings.getPermissionMessageKey(),
                this.settings.getPermissionMessage(), this.getPermissionMessage());
    }

    private String display(CommandSender sender, String key, String original, String current) {
        // Preserve plugin overrides, literal descriptions and the canonical data used for permission refreshes.
        if (key == null || !key.startsWith("waterdog.command.") || !Objects.equals(original, current)
                || !sender.isPlayer() || !PlayerLanguage.isEnabled()) {
            return current;
        }
        String translated = PlayerLanguage.text(sender, key);
        return translated.equals(key) ? current : translated;
    }

    public String getDescription() {
        return this.settings.getDescription();
    }

    public String getUsageMessage() {
        return this.settings.getUsageMessage();
    }

    public String getPermissionMessage() {
        return this.settings.getPermissionMessage();
    }

    /** Localize only an entry built and cached by this command, never an identically named backend entry. */
    public CommandData localizeDescription(CommandSender recipient, CommandData entry) {
        if (entry != this.commandData || !Objects.equals(entry.getDescription(), this.settings.getDescription())) {
            return entry;
        }
        String description = this.getDescriptionFor(recipient);
        if (Objects.equals(description, entry.getDescription())) {
            return entry;
        }
        return new CommandData(entry.getName(), description, entry.getFlags(), entry.getPermission(),
                entry.getAliases(), entry.getSubcommands(), entry.getOverloads());
    }

    public CommandData getCommandData() {
        if (this.commandData == null) {
            this.commandData = this.buildNetworkData();
        }
        return this.commandData;
    }

    public String getPermission() {
        return this.settings.getPermission();
    }

    public Set<String> getAliases() {
        return this.settings.getAliases();
    }

    private CommandData buildNetworkData() {
        // Create command aliases
        Map<String, Set<CommandEnumConstraint>> aliases = new LinkedHashMap<>();
        aliases.put(this.name, EnumSet.of(CommandEnumConstraint.ALLOW_ALIASES));

        for (String alias : this.settings.getAliases()) {
            aliases.put(alias, EnumSet.of(CommandEnumConstraint.ALLOW_ALIASES));
        }

        // Build command parameters
        CommandOverloadData[] overloads = this.buildCommandOverloads();

        return new CommandData(this.name,
                this.getDescription(),
                Collections.emptySet(),
                CommandPermission.ANY,
                new CommandEnumData(this.name + "_aliases", aliases, false),
                Collections.emptyList(),
                overloads);
    }

    protected CommandOverloadData[] buildCommandOverloads() {
        CommandParamData simpleData = new CommandParamData();
        simpleData.setName(this.name);
        simpleData.setOptional(true);
        simpleData.setType(CommandParam.TEXT);
        return new CommandOverloadData[]{new CommandOverloadData(false, new CommandParamData[]{simpleData})};
    }
}
