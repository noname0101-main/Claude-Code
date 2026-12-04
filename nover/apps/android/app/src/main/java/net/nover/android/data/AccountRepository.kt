package net.nover.android.data

import net.nover.android.core.api.Account
import net.nover.android.core.api.Device
import net.nover.android.core.api.SessionInfo
import net.nover.android.data.api.NoverApi

/** Account screens: everything comes from the API; local state follows. */
class AccountRepository(
    private val api: NoverApi,
    private val session: SessionManager,
) {
    suspend fun account(): Account = api.account().also { session.updateEmail(it.user.email) }

    suspend fun devices(): List<Device> = api.devices()

    /** Removes a device; removing this one forgets its key here as well. */
    suspend fun removeDevice(id: String) {
        api.deleteDevice(id)
        if (session.device?.id == id) session.clearDevice()
    }

    suspend fun sessions(): List<SessionInfo> = api.sessions()

    /** Revokes a session; revoking the current one signs out here (the device stays registered). */
    suspend fun revokeSession(info: SessionInfo) {
        api.revokeSession(info.id)
        if (info.current) session.signOut(SignOutReason.User, forgetDevice = false)
    }

    /** Other sessions are signed out by the server; this one stays. */
    suspend fun changePassword(current: String, new: String) = api.changePassword(current, new)

    suspend fun requestEmailVerification() = api.requestEmailVerification()

    suspend fun confirmEmailVerification(code: String) = api.confirmEmailVerification(code)

    /** Deletes the account with its devices and sessions, then wipes everything here. */
    suspend fun deleteAccount(password: String) {
        api.deleteAccount(password)
        session.signOut(SignOutReason.AccountDeleted, forgetDevice = true)
    }
}
