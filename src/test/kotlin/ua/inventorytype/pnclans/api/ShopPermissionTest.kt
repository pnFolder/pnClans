package ua.inventorytype.pnclans.api

import ua.inventorytype.pnclans.api.clan.ClanRole
import ua.inventorytype.pnclans.api.permission.ClanPerms
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShopPermissionTest {
    @Test
    fun shopPurchaseIsRegisteredAndDefaultsAreSafe() {
        assertTrue(ClanPerms.Action.SHOP_PURCHASE in ClanPerms.ALL_PERMISSIONS)
        assertFalse(ClanPerms.Action.SHOP_PURCHASE in ClanRole.MEMBER.defaultPermissions)
        assertTrue(ClanPerms.Action.SHOP_PURCHASE in ClanRole.ELDER.defaultPermissions)
        assertTrue(ClanPerms.Action.SHOP_PURCHASE in ClanRole.DEPUTY.defaultPermissions)
    }

    @Test
    fun permissionListFitsRoleEditor() {
        assertTrue(ClanPerms.ALL_PERMISSIONS.size <= 28)
    }
}
