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

package dev.waterdog.waterdogpe.command.defaults;

import dev.waterdog.waterdogpe.utils.config.PlayerLanguage;
import dev.waterdog.waterdogpe.VersionInfo;
import dev.waterdog.waterdogpe.WaterdogPE;
import dev.waterdog.waterdogpe.command.Command;
import dev.waterdog.waterdogpe.command.CommandSender;
import dev.waterdog.waterdogpe.command.CommandSettings;

public class InfoCommand extends Command {

    public InfoCommand() {
        super("wdinfo", CommandSettings.builder()
                .setDescription("waterdog.command.info.description")
                .setUsageMessage("waterdog.command.info.usage")
                .setPermission("waterdog.command.info.permission")
                .build());
    }

    @Override
    public boolean onExecute(CommandSender sender, String alias, String[] args) {
        VersionInfo versionInfo = WaterdogPE.version();
        PlayerLanguage language = PlayerLanguage.forSender(sender);
        sender.sendMessage("§b" + language.builtin("waterdog.command.info.version", versionInfo.baseVersion()) + "\n" +
                "§3" + language.builtin("waterdog.command.info.build") + ": §b" + versionInfo.buildVersion() + "\n" +
                "§3" + language.builtin("waterdog.command.info.protocol") + ": §b" + versionInfo.latestProtocolVersion() + "\n" +
                "§3" + language.builtin("waterdog.command.info.branch") + ": §b" + versionInfo.branchName() + "§3 " + language.builtin("waterdog.diagnostic.commit") + ":§b " + versionInfo.commitId() + "\n" +
                "§3" + language.builtin("waterdog.command.info.author") + ": §b" + versionInfo.author() + "\n" +
                "§3" + language.builtin("waterdog.command.info.developer") + ": " + (versionInfo.debug() ? "§c" + language.builtin("waterdog.command.info.enabled")
                        : "§a" + language.builtin("waterdog.command.info.disabled")));
        return true;
    }
}
