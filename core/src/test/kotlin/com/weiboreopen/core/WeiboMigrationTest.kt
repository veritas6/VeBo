package com.weiboreopen.core

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class WeiboMigrationTest {
    @Test
    fun `migrations preserve old feed and draft records and match the exported Room schema`() {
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
        assertEquals(1, MIGRATION_1_2.startVersion)
        assertEquals(2, MIGRATION_1_2.endVersion)
        MIGRATION_1_2.migrate(database)
        val sql = encodeMigration(statements)
        statements.clear()
        assertEquals(2, MIGRATION_2_3.startVersion)
        assertEquals(3, MIGRATION_2_3.endVersion)
        MIGRATION_2_3.migrate(database)
        val optionsSql = encodeMigration(statements)
        val schema = File("schemas/com.weiboreopen.core.WeiboDatabase").absolutePath
        val python = System.getenv("PYTHON") ?: "python"
        val script = "migration_sql = $sql\noptions_sql = $optionsSql\n$CHECK_MIGRATION"
        val verification = ProcessBuilder(python, "-", schema).redirectErrorStream(true).start()
        verification.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(script) }
        val output = verification.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, verification.waitFor())
        assertTrue(output.contains("SQLite migration verified"))
    }

    private fun encodeMigration(statements: List<String>): String =
        Json.encodeToString(statements.joinToString(";\n", postfix = ";"))

    private companion object {
        val CHECK_MIGRATION =
            """
            import json, pathlib, sqlite3, sys
            root = pathlib.Path(sys.argv[1])
            def schema(v):
                return json.loads((root / f'{v}.json').read_text(encoding='utf-8'))['database']['entities']
            def install(db, entities):
                for table in entities:
                    db.execute(table['createSql'].replace('${'$'}{TABLE_NAME}', table['tableName']))
            def shape(db, name):
                return db.execute(f'PRAGMA table_info(`{name}`)').fetchall()
            old, new = sqlite3.connect(':memory:'), sqlite3.connect(':memory:')
            install(old, schema(1))
            install(new, schema(2))
            old.execute("INSERT INTO StatusEntity VALUES ('1', 'sample', 123)")
            old.execute("INSERT INTO FeedEntryEntity VALUES ('feed', '1', 1)")
            old.execute("INSERT INTO FeedGapEntity VALUES ('feed', '3', '1')")
            old.execute("INSERT INTO ReadAnchorEntity VALUES ('feed', '1', 17)")
            old.execute("INSERT INTO EmojiEntity VALUES ('[sample]', '/media/emoji.jpg')")
            old.executescript(migration_sql)
            for table in schema(2):
                name = table['tableName']
                assert shape(old, name) == shape(new, name), (name, shape(old, name), shape(new, name))
            assert old.execute('SELECT * FROM StatusEntity').fetchone() == ('1', 'sample', 123, None)
            assert old.execute('SELECT * FROM FeedEntryEntity').fetchone() == ('feed', '1', 1)
            assert old.execute('SELECT * FROM FeedGapEntity').fetchone() == ('feed', '3', '1', None, None)
            assert old.execute('SELECT * FROM ReadAnchorEntity').fetchone() == ('feed', '1', 17, 0)
            assert old.execute('SELECT * FROM EmojiEntity').fetchone() == ('[sample]', '/media/emoji.jpg')
            old.execute("INSERT INTO DraftEntity VALUES ('draft', 'Publish', NULL, NULL, 'text', 100)")
            old.executescript(options_sql)
            newest = sqlite3.connect(':memory:')
            install(newest, schema(3))
            for table in schema(3):
                name = table['tableName']
                assert shape(old, name) == shape(newest, name), (name, shape(old, name), shape(newest, name))
            assert old.execute("SELECT * FROM DraftEntity").fetchone() == ('draft', 'Publish', None, None, 'text', 100, None)
            print('SQLite migration verified')
            """.trimIndent()
    }
}
