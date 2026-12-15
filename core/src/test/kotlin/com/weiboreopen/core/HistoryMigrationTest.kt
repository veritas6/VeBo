package com.weiboreopen.core

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class HistoryMigrationTest {
    @Test
    fun `v3 data survives migration and generated history SQL handles retention and deletion`() {
        val statements = mutableListOf<String>()
        val database =
            Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, method, args ->
                check(method.name == "execSQL")
                statements += args.single() as String
                null
            } as SupportSQLiteDatabase
        assertEquals(3, MIGRATION_3_4.startVersion)
        assertEquals(4, MIGRATION_3_4.endVersion)
        MIGRATION_3_4.migrate(database)
        MIGRATION_4_5.migrate(database)
        MIGRATION_5_6.migrate(database)
        MIGRATION_6_7.migrate(database)
        val sql = encode(statements)
        statements.clear()
        database.clearCachedRows(false)
        val feedSql = encode(statements)
        statements.clear()
        database.clearCachedRows(true)
        val accountSql = encode(statements)
        val verification =
            ProcessBuilder(System.getenv("PYTHON") ?: "python", "-")
                .redirectErrorStream(true)
                .start()
        verification.outputStream.bufferedWriter(Charsets.UTF_8).use {
            it.write("migration_sql = $sql\nfeed_sql = $feedSql\naccount_sql = $accountSql\n$CHECK_HISTORY")
        }
        val output = verification.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, verification.waitFor())
        assertTrue(output.contains("SQLite history verified"))
    }

    private fun encode(statements: List<String>): String =
        Json.encodeToString(statements.joinToString(";", postfix = ";"))

    private companion object {
        // Exercise Room's generated SQL on real SQLite without an Android runtime on the JVM classpath.
        val CHECK_HISTORY =
            """
            import json, pathlib, re, sqlite3
            root = pathlib.Path('schemas/com.weiboreopen.core.WeiboDatabase')
            generated = pathlib.Path('build/generated/ksp/debug/kotlin/com/weiboreopen/core')
            def install(db, version):
                entities = json.loads((root / f'{version}.json').read_text(encoding='utf-8'))['database']['entities']
                for table in entities:
                    db.execute(table['createSql'].replace('${'$'}{TABLE_NAME}', table['tableName']))
                return [table['tableName'] for table in entities]
            def dao(name):
                text = (generated / f'{name}Dao_Impl.kt').read_text(encoding='utf-8')
                return re.findall(r'(?:createQuery\(\): String =|val _sql: String =) "([^"]+)"', text)
            db, fresh = sqlite3.connect(':memory:'), sqlite3.connect(':memory:')
            install(db, 3)
            db.execute("INSERT INTO DraftEntity VALUES ('draft', 'Publish', NULL, NULL, 'text', 100, NULL)")
            db.execute("INSERT INTO FeedEntryEntity VALUES ('home', '100', 100)")
            db.execute("INSERT INTO FeedEntryEntity VALUES ('group:10009', '100', 100)")
            db.execute("INSERT INTO FeedGapEntity VALUES ('home', '100', '90', 'c1', 'g1')")
            db.execute("INSERT INTO FeedGapEntity VALUES ('group:10009', '100', '90', 'c2', 'g2')")
            db.execute("INSERT INTO ReadAnchorEntity VALUES ('home', '100', 12, 100)")
            db.execute("INSERT INTO ReadAnchorEntity VALUES ('group:10009', '100', 12, 100)")
            db.execute("INSERT INTO FeedPreferenceEntity VALUES ('home', 'OldestFirst', 1, 'c1', 1)")
            db.execute("INSERT INTO FeedPreferenceEntity VALUES ('group:10009', 'OldestFirst', 1, 'c2', 1)")
            db.executescript(migration_sql)
            for name in install(fresh, 7):
                assert db.execute(f'PRAGMA table_info({name})').fetchall() == fresh.execute(f'PRAGMA table_info({name})').fetchall()
            assert db.execute('SELECT text FROM DraftEntity').fetchone() == ('text',)
            assert db.execute("SELECT feedKey FROM FeedEntryEntity").fetchall() == [('home',)]
            assert db.execute("SELECT feedKey FROM FeedGapEntity").fetchall() == [('home',)]
            assert db.execute("SELECT feedKey FROM ReadAnchorEntity").fetchall() == [('home',)]
            pref_sql = "SELECT sortOrder, nextCursor, paginationInitialized FROM FeedPreferenceEntity WHERE feedKey=?"
            assert db.execute(pref_sql, ('group:10009',)).fetchone() == ('OldestFirst', None, 0)
            assert db.execute(pref_sql, ('home',)).fetchone() == ('OldestFirst', 'c1', 1)
            db.execute("INSERT INTO MessageCacheEntity VALUES ('dm:threads', '{\"items\":[]}', 100)")
            upsert, recent, ids, prune, delete, clear = dao('BrowseHistory')
            for i in range(305):
                db.execute(upsert, (str(i), i, '{}'))
            db.execute(upsert, ('0', 999, '{"sample":true}'))
            db.execute(prune, (300,))
            rows = db.execute(recent, (300,)).fetchall()
            assert len(rows) == 300 and rows[0] == ('0', 999, '{"sample":true}')
            assert set(db.execute(ids).fetchall()) == {(row[0],) for row in rows}
            db.execute(delete, ('0',))
            assert ('0',) not in db.execute(ids).fetchall()
            db.execute(clear)
            assert db.execute(ids).fetchall() == []
            upsert, recent, delete, clear = dao('SearchHistory')
            for i in range(32):
                db.execute(upsert, (str(i), i))
            db.execute(upsert, ('0', 999))
            rows = db.execute(recent, (30,)).fetchall()
            assert len(rows) == 30 and rows[:2] == [('0', 999), ('31', 31)]
            assert db.execute('SELECT COUNT(*) FROM SearchHistoryEntity').fetchone() == (32,)
            db.execute(delete, ('0',))
            assert db.execute(recent, (30,)).fetchone() == ('31', 31)
            db.execute(clear)
            assert db.execute(recent, (30,)).fetchall() == []
            db.execute("INSERT INTO BrowseHistoryEntity VALUES ('a', 100, '{}')")
            db.execute("INSERT INTO SearchHistoryEntity VALUES ('sample', 100)")
            db.executescript(feed_sql)
            assert db.execute('SELECT COUNT(*) FROM MessageCacheEntity').fetchone() == (0,)
            assert db.execute('SELECT COUNT(*) FROM BrowseHistoryEntity').fetchone() == (1,)
            assert db.execute('SELECT COUNT(*) FROM SearchHistoryEntity').fetchone() == (1,)
            assert db.execute('SELECT COUNT(*) FROM DraftEntity').fetchone() == (1,)
            db.executescript(account_sql)
            assert db.execute('SELECT COUNT(*) FROM BrowseHistoryEntity').fetchone() == (0,)
            assert db.execute('SELECT COUNT(*) FROM SearchHistoryEntity').fetchone() == (0,)
            assert db.execute('SELECT COUNT(*) FROM DraftEntity').fetchone() == (0,)
            print('SQLite history verified')
            """.trimIndent()
    }
}
