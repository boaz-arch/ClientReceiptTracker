package com.company.supportvisit.server

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** What a member may do. Whoever creates a company is its ADMIN. */
enum class Role {
    ADMIN, MANAGER, TECHNICIAN;

    val canSeeEverything: Boolean get() = this != TECHNICIAN
    val canManageCompany: Boolean get() = this == ADMIN
}

data class Member(
    val tenantId: String,
    val userId: String,
    val email: String,
    val name: String,
    val role: Role,
    val joinedAt: Long,
    val lastSeenAt: Long
) {
    fun toJson(): JSONObject = JSONObject()
        .put("userId", userId).put("email", email).put("name", name)
        .put("role", role.name).put("joinedAt", joinedAt).put("lastSeenAt", lastSeenAt)
}

/**
 * Company-level data: members and roles, company profile (branding, email template), plan
 * grants, crash reports and anonymous usage events. Every query is scoped by tenant.
 */
class ForbiddenException(message: String) : Exception(message)

class TeamStore(dbFile: File) {

    private val connection: Connection

    init {
        dbFile.parentFile?.mkdirs()
        connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA busy_timeout=5000")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS members (
                    tenant_id TEXT NOT NULL, user_id TEXT NOT NULL, email TEXT NOT NULL, name TEXT NOT NULL,
                    role TEXT NOT NULL, joined_at INTEGER NOT NULL, last_seen_at INTEGER NOT NULL,
                    PRIMARY KEY (tenant_id, user_id)
                )
                """.trimIndent()
            )
            val hasStatus = st.executeQuery("PRAGMA table_info(members)").use { rs ->
                var found = false
                while (rs.next()) if (rs.getString("name") == "status") found = true
                found
            }
            if (!hasStatus) st.execute("ALTER TABLE members ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'")
            st.execute(
                "CREATE TABLE IF NOT EXISTS member_invites (email TEXT NOT NULL, tenant_id TEXT NOT NULL, " +
                    "role TEXT NOT NULL, invited_by TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY (email, tenant_id))"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS mail_counts (tenant_id TEXT NOT NULL, day TEXT NOT NULL, count INTEGER NOT NULL, " +
                    "PRIMARY KEY (tenant_id, day))"
            )
            st.execute("CREATE INDEX IF NOT EXISTS members_user ON members (user_id)")
            st.execute("CREATE TABLE IF NOT EXISTS company (tenant_id TEXT PRIMARY KEY, data TEXT NOT NULL, updated_at INTEGER NOT NULL)")
            st.execute("CREATE TABLE IF NOT EXISTS plan_grants (tenant_id TEXT PRIMARY KEY, note TEXT NOT NULL, granted_at INTEGER NOT NULL)")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS crashes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, tenant_id TEXT NOT NULL, received_at INTEGER NOT NULL,
                    app_version TEXT NOT NULL, android TEXT NOT NULL, device TEXT NOT NULL, stack TEXT NOT NULL
                )
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS events (
                    tenant_id TEXT NOT NULL, day TEXT NOT NULL, name TEXT NOT NULL, count INTEGER NOT NULL,
                    PRIMARY KEY (tenant_id, day, name)
                )
                """.trimIndent()
            )
        }
    }

    // region Members

    /**
     * The signed-in person's company membership. Each person belongs to one company:
     * an active membership wins; otherwise a pending invitation joins them to that company.
     * Without either they must create a company ([NoCompanyException]); a person whose only
     * membership was removed is refused.
     */
    @Synchronized
    fun resolve(user: UserAccount, now: Long = System.currentTimeMillis()): Member {
        activeMembership(user.userId)?.let { existing ->
            connection.prepareStatement(
                "UPDATE members SET email = ?, name = ?, last_seen_at = ? WHERE tenant_id = ? AND user_id = ?"
            ).use { ps ->
                ps.setString(1, user.email); ps.setString(2, user.name); ps.setLong(3, now)
                ps.setString(4, existing.tenantId); ps.setString(5, user.userId); ps.executeUpdate()
            }
            return existing.copy(email = user.email, name = user.name, lastSeenAt = now)
        }
        // Invitations are never accepted automatically: the person chooses (see [acceptInvite]).
        val pending = invitesFor(user.email)
        if (pending.isEmpty() && hasRemovedMembership(user.userId)) throw ForbiddenException("member_removed")
        throw NoCompanyException(pending)
    }

    /** Pending invitations for [email], with the inviting company's name. */
    @Synchronized
    fun invitesFor(email: String): List<JSONObject> =
        connection.prepareStatement("SELECT tenant_id, role, created_at FROM member_invites WHERE email = ? ORDER BY created_at").use { ps ->
            ps.setString(1, email)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(JSONObject().put("tenantId", rs.getString(1)).put("role", rs.getString(2)).put("createdAt", rs.getLong(3)))
                }
            }
        }.onEach { it.put("companyName", company(it.getString("tenantId")).optString("name")) }

    /**
     * Joins the company that invited [user] (also lets back in someone the admin removed
     * earlier). Other pending invitations are dropped.
     */
    @Synchronized
    fun acceptInvite(user: UserAccount, tenantId: String, now: Long = System.currentTimeMillis()): Member {
        if (activeMembership(user.userId) != null) throw IllegalArgumentException("Already in a company")
        val role = connection.prepareStatement("SELECT role FROM member_invites WHERE email = ? AND tenant_id = ?").use { ps ->
            ps.setString(1, user.email); ps.setString(2, tenantId)
            ps.executeQuery().use { rs -> if (rs.next()) runCatching { Role.valueOf(rs.getString(1)) }.getOrDefault(Role.TECHNICIAN) else null }
        } ?: throw ForbiddenException("no_invitation")
        addMember(tenantId, user, role, now)
        connection.prepareStatement("DELETE FROM member_invites WHERE email = ?").use { ps -> ps.setString(1, user.email); ps.executeUpdate() }
        return member(tenantId, user.userId)!!
    }

    /** When the company was created (its first member joined); 0 if unknown. */
    @Synchronized
    fun companyCreatedAt(tenantId: String): Long =
        connection.prepareStatement("SELECT MIN(joined_at) FROM members WHERE tenant_id = ?").use { ps ->
            ps.setString(1, tenantId); ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else 0L }
        }

    /** Report emails sent today by every company together. */
    @Synchronized
    fun mailSentToday(day: String): Int =
        connection.prepareStatement("SELECT COALESCE(SUM(count), 0) FROM mail_counts WHERE day = ?").use { ps ->
            ps.setString(1, day); ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    /** Starts a new company with [user] as its admin. */
    @Synchronized
    fun createCompany(user: UserAccount, name: String, now: Long = System.currentTimeMillis()): Member {
        if (activeMembership(user.userId) != null) throw IllegalArgumentException("Already in a company")
        val tenantId = "c-${java.util.UUID.randomUUID()}"
        addMember(tenantId, user, Role.ADMIN, now)
        updateCompany(tenantId, JSONObject().put("name", name.trim().take(120)), now)
        return member(tenantId, user.userId)!!
    }

    /** Before email sign-in, members were keyed by their Microsoft id: keep it so their data stays theirs. */
    @Synchronized
    fun legacyUserIdForEmail(email: String): String? =
        connection.prepareStatement("SELECT user_id FROM members WHERE email = ? ORDER BY last_seen_at DESC LIMIT 1").use { ps ->
            ps.setString(1, email.trim().lowercase())
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }

    private fun addMember(tenantId: String, user: UserAccount, role: Role, now: Long) {
        connection.prepareStatement(
            "INSERT OR REPLACE INTO members (tenant_id, user_id, email, name, role, joined_at, last_seen_at, status) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE')"
        ).use { ps ->
            ps.setString(1, tenantId); ps.setString(2, user.userId); ps.setString(3, user.email)
            ps.setString(4, user.name); ps.setString(5, role.name); ps.setLong(6, now); ps.setLong(7, now)
            ps.executeUpdate()
        }
    }

    private fun activeMembership(userId: String): Member? =
        connection.prepareStatement("SELECT * FROM members WHERE user_id = ? AND status = 'ACTIVE' ORDER BY joined_at LIMIT 1").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toMember() else null }
        }

    private fun hasRemovedMembership(userId: String): Boolean =
        connection.prepareStatement("SELECT 1 FROM members WHERE user_id = ? AND status = 'REMOVED'").use { ps ->
            ps.setString(1, userId); ps.executeQuery().use { it.next() }
        }

    // Invitations: an admin invites an email address; that person joins when they sign in.

    @Synchronized
    fun createInvite(tenantId: String, email: String, role: Role, invitedBy: String, now: Long = System.currentTimeMillis()) {
        // One invitation per company and email: a company can only replace its own.
        connection.prepareStatement(
            "INSERT INTO member_invites (email, tenant_id, role, invited_by, created_at) VALUES (?, ?, ?, ?, ?) " +
                "ON CONFLICT (email, tenant_id) DO UPDATE SET role = excluded.role, invited_by = excluded.invited_by, created_at = excluded.created_at"
        ).use { ps ->
            ps.setString(1, email); ps.setString(2, tenantId); ps.setString(3, role.name); ps.setString(4, invitedBy); ps.setLong(5, now)
            ps.executeUpdate()
        }
    }

    /** True when [email] already works in a company (it can't be invited to another). */
    @Synchronized
    fun isActiveMemberAnywhere(email: String): Boolean =
        connection.prepareStatement("SELECT 1 FROM members WHERE email = ? AND status = 'ACTIVE'").use { ps ->
            ps.setString(1, email); ps.executeQuery().use { it.next() }
        }

    @Synchronized
    fun invites(tenantId: String): List<JSONObject> =
        connection.prepareStatement("SELECT email, role, created_at FROM member_invites WHERE tenant_id = ? ORDER BY created_at").use { ps ->
            ps.setString(1, tenantId)
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(JSONObject().put("email", rs.getString(1)).put("role", rs.getString(2)).put("createdAt", rs.getLong(3))) }
            }
        }

    @Synchronized
    fun deleteInvite(tenantId: String, email: String): Boolean =
        connection.prepareStatement("DELETE FROM member_invites WHERE tenant_id = ? AND email = ?").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, email.trim().lowercase()); ps.executeUpdate() > 0
        }

    /** Daily cap on visit report emails per company. Returns false when the cap is reached. */
    @Synchronized
    fun takeMailQuota(tenantId: String, day: String, limit: Int): Boolean {
        val used = connection.prepareStatement("SELECT count FROM mail_counts WHERE tenant_id = ? AND day = ?").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, day); ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
        if (used >= limit) return false
        connection.prepareStatement(
            "INSERT INTO mail_counts (tenant_id, day, count) VALUES (?, ?, 1) " +
                "ON CONFLICT (tenant_id, day) DO UPDATE SET count = count + 1"
        ).use { ps -> ps.setString(1, tenantId); ps.setString(2, day); ps.executeUpdate() }
        return true
    }

    /** Account deletion carried out: the person leaves the company. */
    @Synchronized
    fun deleteMember(tenantId: String, userId: String) {
        connection.prepareStatement("DELETE FROM members WHERE tenant_id = ? AND user_id = ?").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, userId); ps.executeUpdate()
        }
    }

    @Synchronized
    fun member(tenantId: String, userId: String): Member? =
        connection.prepareStatement("SELECT * FROM members WHERE tenant_id = ? AND user_id = ? AND status = 'ACTIVE'").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, userId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.toMember() else null }
        }

    @Synchronized
    fun members(tenantId: String): List<Member> =
        connection.prepareStatement("SELECT * FROM members WHERE tenant_id = ? AND status = 'ACTIVE' ORDER BY name COLLATE NOCASE").use { ps ->
            ps.setString(1, tenantId)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.toMember()) } }
        }

    @Synchronized
    fun memberCount(tenantId: String): Int =
        connection.prepareStatement("SELECT COUNT(*) FROM members WHERE tenant_id = ? AND status = 'ACTIVE'").use { ps ->
            ps.setString(1, tenantId); ps.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }

    /** Changes a member's role. Refuses to remove the company's last admin. */
    @Synchronized
    fun setRole(tenantId: String, userId: String, role: Role): Boolean {
        val target = member(tenantId, userId) ?: return false
        if (target.role == Role.ADMIN && role != Role.ADMIN && members(tenantId).count { it.role == Role.ADMIN } <= 1) {
            throw IllegalArgumentException("A company needs at least one admin")
        }
        connection.prepareStatement("UPDATE members SET role = ? WHERE tenant_id = ? AND user_id = ?").use { ps ->
            ps.setString(1, role.name); ps.setString(2, tenantId); ps.setString(3, userId); ps.executeUpdate()
        }
        return true
    }

    /** Blocks the member: they can't use the company again until re-added. False if not a member. */
    @Synchronized
    fun removeMember(tenantId: String, userId: String): Boolean {
        val target = member(tenantId, userId) ?: return false
        if (target.role == Role.ADMIN && members(tenantId).count { it.role == Role.ADMIN } <= 1) {
            throw IllegalArgumentException("A company needs at least one admin")
        }
        connection.prepareStatement("UPDATE members SET status = 'REMOVED' WHERE tenant_id = ? AND user_id = ?").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, userId); ps.executeUpdate()
        }
        return true
    }

    /** Lets a removed member back in (as technician), unless they have joined another company since. */
    @Synchronized
    fun restoreMember(tenantId: String, userId: String): Boolean {
        if (activeMembership(userId) != null) throw IllegalArgumentException("They are in another company now")
        return connection.prepareStatement(
            "UPDATE members SET status = 'ACTIVE', role = 'TECHNICIAN' WHERE tenant_id = ? AND user_id = ? AND status = 'REMOVED'"
        ).use { ps -> ps.setString(1, tenantId); ps.setString(2, userId); ps.executeUpdate() > 0 }
    }

    @Synchronized
    fun removedMembers(tenantId: String): List<Member> =
        connection.prepareStatement("SELECT * FROM members WHERE tenant_id = ? AND status = 'REMOVED'").use { ps ->
            ps.setString(1, tenantId)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.toMember()) } }
        }


    private fun java.sql.ResultSet.toMember() = Member(
        getString("tenant_id"), getString("user_id"), getString("email"), getString("name"),
        runCatching { Role.valueOf(getString("role")) }.getOrDefault(Role.TECHNICIAN),
        getLong("joined_at"), getLong("last_seen_at")
    )

    // endregion

    // region Company profile

    /** Company setting kept out of [companyFields]: changed only through its own admin endpoint. */
    private val REQUIRE_TWO_STEP = "requireTwoStep"

    /** Fields an admin may set. Anything else in the request is ignored. */
    private val companyFields = listOf(
        "name", "address", "companyNumber", "phone", "email", "website",
        "emailRecipients", "emailSubjectTemplate", "emailBodyTemplate", "hasLogo",
        // Company-wide app settings (report sections, billing) pushed by an admin.
        "settings"
    )

    @Synchronized
    fun company(tenantId: String): JSONObject =
        connection.prepareStatement("SELECT data, updated_at FROM company WHERE tenant_id = ?").use { ps ->
            ps.setString(1, tenantId)
            ps.executeQuery().use { rs ->
                if (rs.next()) JSONObject(rs.getString(1)).put("updatedAt", rs.getLong(2)) else JSONObject().put("updatedAt", 0)
            }
        }

    @Synchronized
    fun updateCompany(tenantId: String, changes: JSONObject, now: Long = System.currentTimeMillis()): JSONObject {
        val current = company(tenantId).apply { remove("updatedAt") }
        companyFields.forEach { key -> if (changes.has(key)) current.put(key, changes.get(key)) }
        connection.prepareStatement("INSERT OR REPLACE INTO company (tenant_id, data, updated_at) VALUES (?, ?, ?)").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, current.toString()); ps.setLong(3, now); ps.executeUpdate()
        }
        return current.put("updatedAt", now)
    }

    /** Whether every member must use 2-step verification (set only through [setRequireTwoStep]). */
    @Synchronized
    fun requiresTwoStep(tenantId: String): Boolean = company(tenantId).optBoolean(REQUIRE_TWO_STEP, false)

    @Synchronized
    fun setRequireTwoStep(tenantId: String, required: Boolean, now: Long = System.currentTimeMillis()) {
        val current = company(tenantId).apply { remove("updatedAt") }.put(REQUIRE_TWO_STEP, required)
        connection.prepareStatement("INSERT OR REPLACE INTO company (tenant_id, data, updated_at) VALUES (?, ?, ?)").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, current.toString()); ps.setLong(3, now); ps.executeUpdate()
        }
    }

    /** Whether [userId] is an active member of [tenantId]. */
    @Synchronized
    fun isActiveMember(tenantId: String, userId: String): Boolean = members(tenantId).any { it.userId == userId }

    // endregion

    /** For the operator: every company with its name and number of active members. */
    @Synchronized
    fun companies(): List<Triple<String, String, Int>> =
        connection.createStatement().use { st ->
            st.executeQuery(
                "SELECT m.tenant_id, COALESCE(c.data, '{}'), COUNT(*) FROM members m LEFT JOIN company c ON c.tenant_id = m.tenant_id " +
                    "WHERE m.status = 'ACTIVE' GROUP BY m.tenant_id ORDER BY MIN(m.joined_at)"
            ).use { rs ->
                buildList { while (rs.next()) add(Triple(rs.getString(1), JSONObject(rs.getString(2)).optString("name"), rs.getInt(3))) }
            }
        }

    // region Plans (the vendor can grant Pro for free)

    @Synchronized
    fun hasProGrant(tenantId: String): Boolean =
        connection.prepareStatement("SELECT 1 FROM plan_grants WHERE tenant_id = ?").use { ps ->
            ps.setString(1, tenantId); ps.executeQuery().use { it.next() }
        }

    @Synchronized
    fun grantPro(tenantId: String, note: String) {
        connection.prepareStatement("INSERT OR REPLACE INTO plan_grants (tenant_id, note, granted_at) VALUES (?, ?, ?)").use { ps ->
            ps.setString(1, tenantId); ps.setString(2, note); ps.setLong(3, System.currentTimeMillis()); ps.executeUpdate()
        }
    }

    @Synchronized
    fun revokePro(tenantId: String) {
        connection.prepareStatement("DELETE FROM plan_grants WHERE tenant_id = ?").use { ps ->
            ps.setString(1, tenantId); ps.executeUpdate()
        }
    }

    @Synchronized
    fun grants(): List<Pair<String, String>> =
        connection.createStatement().use { st ->
            st.executeQuery("SELECT tenant_id, note FROM plan_grants ORDER BY granted_at").use { rs ->
                buildList { while (rs.next()) add(rs.getString(1) to rs.getString(2)) }
            }
        }

    // endregion

    // region Crash reports and usage events (no personal data)

    @Synchronized
    fun addCrash(tenantId: String, report: JSONObject) {
        connection.prepareStatement(
            "INSERT INTO crashes (tenant_id, received_at, app_version, android, device, stack) VALUES (?, ?, ?, ?, ?, ?)"
        ).use { ps ->
            ps.setString(1, tenantId); ps.setLong(2, System.currentTimeMillis())
            ps.setString(3, report.optString("appVersion").take(40))
            ps.setString(4, report.optString("android").take(20))
            ps.setString(5, report.optString("device").take(80))
            ps.setString(6, report.optString("stack").take(20_000))
            ps.executeUpdate()
        }
        // Keep the table bounded.
        connection.createStatement().use {
            it.execute("DELETE FROM crashes WHERE id NOT IN (SELECT id FROM crashes ORDER BY id DESC LIMIT 5000)")
        }
    }

    @Synchronized
    fun recentCrashes(limit: Int = 20): JSONArray =
        connection.prepareStatement("SELECT received_at, app_version, android, device, stack FROM crashes ORDER BY id DESC LIMIT ?").use { ps ->
            ps.setInt(1, limit)
            ps.executeQuery().use { rs ->
                JSONArray().apply {
                    while (rs.next()) put(
                        JSONObject().put("receivedAt", rs.getLong(1)).put("appVersion", rs.getString(2))
                            .put("android", rs.getString(3)).put("device", rs.getString(4)).put("stack", rs.getString(5))
                    )
                }
            }
        }

    /** Counts per event name per day: no user ids, no content. */
    @Synchronized
    fun addEvents(tenantId: String, day: String, names: List<String>) {
        names.filter { it.matches(Regex("^[a-z_]{1,40}$")) }.groupingBy { it }.eachCount().forEach { (name, count) ->
            connection.prepareStatement(
                "INSERT INTO events (tenant_id, day, name, count) VALUES (?, ?, ?, ?) " +
                    "ON CONFLICT (tenant_id, day, name) DO UPDATE SET count = count + excluded.count"
            ).use { ps ->
                ps.setString(1, tenantId); ps.setString(2, day); ps.setString(3, name); ps.setInt(4, count); ps.executeUpdate()
            }
        }
    }

    @Synchronized
    fun eventCounts(tenantId: String): Map<String, Int> =
        connection.prepareStatement("SELECT name, SUM(count) FROM events WHERE tenant_id = ? GROUP BY name").use { ps ->
            ps.setString(1, tenantId)
            ps.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getInt(2)) } }
        }

    // endregion
}
