package moe.ouom.neriplayer.mod.broker

import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.manifest.ModPermission

/** 模组自己那个平台的账号 */
internal class AccountOperations(accounts: ModAccounts) {
    val all: Map<String, Operation> = mapOf(
        "account.session" to Operation(ModPermission.Account) { mod, _ -> accounts.session(mod) },
        "account.state" to Operation(ModPermission.Account) { mod, _ -> accounts.state(mod) },
        "account.save" to Operation(ModPermission.Account, accounts::save),
        "account.update" to Operation(ModPermission.Account, accounts::update),
        "account.expire" to Operation(ModPermission.Account, accounts::expire)
    )
}
