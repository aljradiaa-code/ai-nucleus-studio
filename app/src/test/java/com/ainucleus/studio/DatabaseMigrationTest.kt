package com.ainucleus.studio

import com.ainucleus.studio.data.db.AppMigrations
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * اختبار ترحيل قاعدة البيانات (المرحلة 6) على JVM خالص عبر sqlite-jdbc:
 *  - يبني قاعدة إصدار 2 من ملف المخطط المُصدَّر `2.json` (نفس CREATE TABLE/INDEX الذي يولّده Room).
 *  - يُدخل بيانات حقيقية (نماذج/تقييمات/إصدارات) قبل الترحيل.
 *  - ينفّذ عبارات `AppMigrations.SQL_2_3` حرفياً (نفس ما ينفّذه Room على الجهاز).
 *  - يقارن المخطط الناتج كاملاً (أعمدة/أنواع/قيم افتراضية/مفاتيح/فهارس) مع `3.json`، ويتحقق من حفظ البيانات.
 *
 * ملاحظة: عبارات الترحيل في [AppMigrations] هي المصدر الوحيد (Single Source) الذي يستخدمه Room
 * في التطبيق ويستخدمه هذا الاختبار هنا؛ فلا يمكن أن يمرّ اختبار بنسخة تختلف عمّا يُطبَّق فعلياً.
 */
class DatabaseMigrationTest {

    // ------------------------------------------------------------------ helpers

    private fun schemaDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        val candidates = mutableListOf<File>()
        repeat(6) {
            val d = dir ?: return@repeat
            candidates += File(d, "app/schemas/com.ainucleus.studio.data.db.AppDatabase")
            candidates += File(d, "schemas/com.ainucleus.studio.data.db.AppDatabase")
            dir = d.parentFile
        }
        return candidates.firstOrNull { it.isDirectory }
            ?: error("لم يُعثر على مجلد المخططات (user.dir=${System.getProperty("user.dir")})")
    }

    private fun schema(version: Int): JSONObject {
        val f = File(schemaDir(), "$version.json")
        assertTrue("ملف المخطط $version.json مفقود", f.isFile)
        return JSONObject(f.readText(Charsets.UTF_8)).getJSONObject("database")
    }

    private fun JSONObject.entities(): List<JSONObject> {
        val arr = getJSONArray("entities")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun JSONObject.fields(): List<JSONObject> {
        val arr = getJSONArray("fields")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun JSONObject.indices(): List<JSONObject> {
        val arr = optJSONArray("indices") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun JSONObject.foreignKeys(): List<JSONObject> {
        val arr = optJSONArray("foreignKeys") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun JSONObject.tableName(): String = getString("tableName")

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    private fun <T> Connection.query(sql: String, map: (java.sql.ResultSet) -> T): List<T> =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                val out = mutableListOf<T>()
                while (rs.next()) out += map(rs)
                out
            }
        }

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    private fun connect(): Connection {
        Class.forName("org.sqlite.JDBC")
        val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.exec("PRAGMA foreign_keys = ON")
        return conn
    }

    /** يبني قاعدة كاملة من ملف مخطط Room المُصدَّر (الجداول + الفهارس + setupQueries). */
    private fun Connection.buildFromSchema(db: JSONObject) {
        db.entities().forEach { e ->
            val table = e.tableName()
            exec(e.getString("createSql").replace("\${TABLE_NAME}", table))
            e.indices().forEach { idx ->
                exec(idx.getString("createSql").replace("\${TABLE_NAME}", table))
            }
        }
        val setup = db.optJSONArray("setupQueries") ?: JSONArray()
        (0 until setup.length()).forEach { exec(setup.getString(it)) }
    }

    /** يطبّق ترحيلاً افتراضياً من خريطة [AppMigrations] (نفس SQL الذي ينفّذه Room). */
    private fun Connection.applyEdge(from: Int, to: Int) {
        val sqls = AppMigrations.sqlByEdge[from to to]
        assertNotNull("لا يوجد ترحيل مسجّل للانتقال $from → $to", sqls)
        sqls!!.forEach { exec(it) }
    }

    /**
     * يقارن مخطط قاعدة SQLite الفعلي مع ملف مخطط Room المُصدَّر:
     * الأعمدة (الاسم/النوع/notNull/الافتراضي/المفتاح)، الفهارس، المفاتيح الأجنبية، والجداول.
     */
    private fun assertSchemaMatches(conn: Connection, db: JSONObject) {
        val expectedTables = db.entities().map { it.tableName() }.toSet()
        val actualTables = conn.query(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name <> 'room_master_table'"
        ) { it.getString(1) }.toSet()
        assertEquals("مجموعة الجداول لا تطابق المخطط", expectedTables, actualTables)

        val expectedViews = db.optJSONArray("views")?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("name") } } ?: emptyList()
        val actualViews = conn.query("SELECT name FROM sqlite_master WHERE type='view'") { it.getString(1) }
        assertEquals("الـ views لا تطابق المخطط", expectedViews.toSet(), actualViews.toSet())

        db.entities().forEach { e ->
            val table = e.tableName()

            // ---- الأعمدة
            data class Col(val name: String, val type: String, val notNull: Boolean, val dflt: String?, val pk: Int)
            val actualCols = conn.query("PRAGMA table_info(`$table`)") { rs ->
                Col(
                    name = rs.getString("name"),
                    type = rs.getString("type").trim().uppercase(),
                    notNull = rs.getInt("notnull") != 0 || rs.getInt("pk") > 0,
                    dflt = rs.getString("dflt_value")?.trim(),
                    pk = rs.getInt("pk")
                )
            }.associateBy { it.name }

            val pkCols = e.getJSONObject("primaryKey").getJSONArray("columnNames").strings()
            val expectedCols = e.fields().map { f ->
                Col(
                    name = f.getString("columnName"),
                    type = f.getString("affinity").trim().uppercase(),
                    notNull = f.getBoolean("notNull"),
                    dflt = if (f.has("defaultValue") && !f.isNull("defaultValue")) f.get("defaultValue").toString().trim() else null,
                    pk = pkCols.indexOf(f.getString("columnName")).let { if (it >= 0) it + 1 else 0 }
                )
            }.associateBy { it.name }

            assertEquals("أعمدة الجدول $table لا تطابق المخطط v${db.getInt("version")}", expectedCols, actualCols)

            // ---- الفهارس
            data class Idx(val name: String, val unique: Boolean, val cols: List<String>)
            val actualIdxNames = conn.query(
                "PRAGMA index_list(`$table`)"
            ) { rs -> rs.getString("name") to rs.getInt("unique") }
                .filterNot { it.first.startsWith("sqlite_autoindex_") }
            val actualIdx = actualIdxNames.map { (name, unique) ->
                val cols = conn.query("PRAGMA index_info(`$name`)") { it.getString("name") }
                Idx(name, unique != 0, cols)
            }.toSet()
            val expectedIdx = e.indices().map { idx ->
                Idx(
                    name = idx.getString("name"),
                    unique = idx.optBoolean("unique", false),
                    cols = idx.getJSONArray("columnNames").strings()
                )
            }.toSet()
            assertEquals("فهارس الجدول $table لا تطابق المخطط", expectedIdx, actualIdx)

            // ---- المفاتيح الأجنبية
            data class Fk(val table: String, val columns: List<String>, val refTable: String, val refColumns: List<String>, val onDelete: String, val onUpdate: String)
            data class FkRow(val id: Int, val seq: Int, val table: String, val from: String, val to: String, val onDelete: String, val onUpdate: String)
            val fkRows = conn.query("PRAGMA foreign_key_list(`$table`)") { rs ->
                FkRow(rs.getInt("id"), rs.getInt("seq"), rs.getString("table"), rs.getString("from"), rs.getString("to"), rs.getString("on_delete"), rs.getString("on_update"))
            }
            val actualFks = fkRows.groupBy { it.id }.values.map { rows ->
                val ordered = rows.sortedBy { it.seq }
                Fk(
                    table = table, columns = ordered.map { it.from }, refTable = ordered.first().table,
                    refColumns = ordered.map { it.to }, onDelete = ordered.first().onDelete, onUpdate = ordered.first().onUpdate
                )
            }.toSet()
            val expectedFks = e.foreignKeys().map { fk ->
                Fk(
                    table = table,
                    columns = fk.getJSONArray("columns").strings(),
                    refTable = fk.getString("table"),
                    refColumns = fk.getJSONArray("referencedColumns").strings(),
                    onDelete = fk.optString("onDelete", "NO ACTION"),
                    onUpdate = fk.optString("onUpdate", "NO ACTION")
                )
            }.toSet()
            assertEquals("المفاتيح الأجنبية للجدول $table لا تطابق المخطط", expectedFks, actualFks)
        }
    }

    // ------------------------------------------------------------------ tests

    @Test
    fun schema_2_to_3_migration_preserves_data_and_matches_exported_schema() {
        connect().use { conn ->
            conn.buildFromSchema(schema(2))
            // قاعدة v2 صالحة ومطابقة للمخطط قبل الترحيل
            assertSchemaMatches(conn, schema(2))

            // بيانات واقعية قبل الترحيل — تشمل قيماً NULL وحالات حدود
            conn.exec(
                """INSERT INTO models (id,name,version,filePath,downloadUrl,expectedSizeBytes,downloadedBytes,
                   sha256Expected,sha256Actual,status,quantization,format,isActive,createdAt,updatedAt,errorMessage)
                   VALUES (1,'Qwen2.5','1.0','/models/qwen.gguf','https://example.invalid/qwen.gguf',1048576,1048576,
                   'aa11','AA11','verified','Q4_K_M','gguf',1,100,200,NULL)"""
            )
            conn.exec(
                """INSERT INTO models (id,name,version,filePath,downloadUrl,expectedSizeBytes,downloadedBytes,
                   sha256Expected,sha256Actual,status,quantization,format,isActive,createdAt,updatedAt,errorMessage)
                   VALUES (2,'Broken','0.9','/models/broken.gguf','',2048,1024,
                   NULL,NULL,'downloading','Q8_0','gguf',0,300,400,'انقطاع التنزيل')"""
            )
            conn.exec(
                """INSERT INTO evaluations (id,modelId,modelVersion,evalType,totalQuestions,correctAnswers,accuracy,
                   avgLatencyMs,notes,passed,createdAt)
                   VALUES (1,1,'1.0','comprehension',10,7,0.7,1200,NULL,1,500)"""
            )
            conn.exec(
                """INSERT INTO evaluations (id,modelId,modelVersion,evalType,totalQuestions,correctAnswers,accuracy,
                   avgLatencyMs,notes,passed,createdAt)
                   VALUES (2,2,'0.9','dataset_val',8,2,0.25,900,'دقة=25% exact=25% F1=0.400',0,600)"""
            )
            conn.exec(
                """INSERT INTO model_versions (id,modelId,versionLabel,versionCode,parentVersion,trainingMethod,
                   datasetId,filePath,sha256,status,notes,createdAt)
                   VALUES (1,1,'v0',0,NULL,'base',NULL,'/models/qwen.gguf','AA11','current','الإصدار الأساس',700)"""
            )
            conn.exec(
                """INSERT INTO model_versions (id,modelId,versionLabel,versionCode,parentVersion,trainingMethod,
                   datasetId,filePath,sha256,status,notes,createdAt)
                   VALUES (2,1,'v1',1,0,'lora',NULL,'/models/qwen-v1.gguf','bb22','candidate',NULL,800)"""
            )

            // تطبيق الترحيل الفعلي 2 → 3
            conn.applyEdge(2, 3)

            // 1) المخطط الناتج يطابق 3.json المُصدَّر من Room حرفياً
            assertSchemaMatches(conn, schema(3))

            // 2) البيانات محفوظة بالكامل والقيم الافتراضية للأعمدة الجديدة = 0
            data class ModelRow(val name: String, val status: String, val sha: String?, val err: String?, val active: Int, val verifiedAt: Long)
            val models = conn.query("SELECT name,status,sha256Actual,errorMessage,isActive,lastVerifiedAt FROM models ORDER BY id") { rs ->
                ModelRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getLong(6))
            }
            assertEquals(2, models.size)
            assertEquals(ModelRow("Qwen2.5", "verified", "AA11", null, 1, 0L), models[0])
            assertEquals(ModelRow("Broken", "downloading", null, "انقطاع التنزيل", 0, 0L), models[1])

            data class EvalRow(val total: Int, val correct: Int, val acc: Double, val notes: String?, val passed: Int, val f1: Double)
            val evals = conn.query("SELECT totalQuestions,correctAnswers,accuracy,notes,passed,f1Score FROM evaluations ORDER BY id") { rs ->
                EvalRow(rs.getInt(1), rs.getInt(2), rs.getDouble(3), rs.getString(4), rs.getInt(5), rs.getDouble(6))
            }
            assertEquals(2, evals.size)
            assertEquals(EvalRow(10, 7, 0.7, null, 1, 0.0), evals[0])
            assertEquals(EvalRow(8, 2, 0.25, "دقة=25% exact=25% F1=0.400", 0, 0.0), evals[1])

            data class VerRow(val label: String, val code: Int, val status: String, val notes: String?, val size: Long, val verifiedAt: Long)
            val vers = conn.query("SELECT versionLabel,versionCode,status,notes,sizeBytes,lastVerifiedAt FROM model_versions ORDER BY id") { rs ->
                VerRow(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6))
            }
            assertEquals(2, vers.size)
            assertEquals(VerRow("v0", 0, "current", "الإصدار الأساس", 0L, 0L), vers[0])
            assertEquals(VerRow("v1", 1, "candidate", null, 0L, 0L), vers[1])

            // 3) الأعمدة الجديدة قابلة للكتابة (النماذج/الإصدارات/التقييمات كما تكتبها الخدمات فعلياً)
            conn.exec("UPDATE models SET lastVerifiedAt = 123456789 WHERE id = 1")
            conn.exec("UPDATE evaluations SET f1Score = 0.42 WHERE id = 1")
            conn.exec("UPDATE model_versions SET sizeBytes = 987654321, lastVerifiedAt = 123456789 WHERE id = 1")
            assertEquals(123456789L, conn.query("SELECT lastVerifiedAt FROM models WHERE id = 1") { it.getLong(1) }.single())
            assertEquals(0.42, conn.query("SELECT f1Score FROM evaluations WHERE id = 1") { it.getDouble(1) }.single(), 1e-6)
            val ver = conn.query("SELECT sizeBytes,lastVerifiedAt FROM model_versions WHERE id = 1") { it.getLong(1) to it.getLong(2) }.single()
            assertEquals(987654321L to 123456789L, ver)

            // 4) القيود المرجعية (CASCADE) ما زالت تعمل بعد الترحيل
            assertEquals(1, conn.query("SELECT COUNT(*) FROM evaluations WHERE modelId = 2") { it.getInt(1) }.single())
            conn.exec("DELETE FROM models WHERE id = 2")
            assertEquals(0, conn.query("SELECT COUNT(*) FROM evaluations WHERE modelId = 2") { it.getInt(1) }.single())
            assertNull(conn.query("SELECT sha256Actual FROM models WHERE id = 2") { it.getString(1) }.firstOrNull())
        }
    }

    @Test
    fun migrationSqlMatchesExportedSchemaDiffExactly() {
        val v2 = schema(2)
        val v3 = schema(3)
        assertEquals(2, v2.getInt("version"))
        assertEquals(3, v3.getInt("version"))

        data class ColDef(val table: String, val column: String, val affinity: String, val default: String?)

        val oldCols = v2.entities().flatMap { e ->
            e.fields().map { f -> e.tableName() to f }
        }.associate { (t, f) ->
            (t to f.getString("columnName")) to ColDef(
                t, f.getString("columnName"), f.getString("affinity").uppercase(),
                if (f.has("defaultValue") && !f.isNull("defaultValue")) f.get("defaultValue").toString() else null
            )
        }
        val newCols = v3.entities().flatMap { e ->
            e.fields().map { f -> e.tableName() to f }
        }.associate { (t, f) ->
            (t to f.getString("columnName")) to ColDef(
                t, f.getString("columnName"), f.getString("affinity").uppercase(),
                if (f.has("defaultValue") && !f.isNull("defaultValue")) f.get("defaultValue").toString() else null
            )
        }

        // لا جداول محذوفة/مضافة ولا أعمدة محذوفة أو معدّلة — إضافات فقط (ترحيل آمن غير مدمّر)
        assertEquals("تغيّرت قائمة الجداول", v2.entities().map { it.tableName() }.toSet(), v3.entities().map { it.tableName() }.toSet())
        val removed = oldCols.keys - newCols.keys
        assertTrue("لا يُسمح بحذف أعمدة في ترحيل غير مدمّر: $removed", removed.isEmpty())
        val changed = (oldCols.keys intersect newCols.keys).filter { oldCols[it] != newCols[it] }
        assertTrue("لا يُسمح بتعديل أعمدة موجودة: $changed", changed.isEmpty())
        val added = newCols.filterKeys { it !in oldCols.keys }.values.toSet()
        assertEquals("عدد الأعمدة المضافة غير متوقع", 4, added.size)

        // استخراج الأعمدة من SQL الترحيل الفعلي ومقارنتها بالفارق بين المخططين
        val regex = Regex("""ALTER\s+TABLE\s+[`"]?(\w+)[`"]?\s+ADD\s+COLUMN\s+[`"]?(\w+)[`"]?\s+(\w+)(?:\s+NOT\s+NULL)?(?:\s+DEFAULT\s+(\S+))?""", RegexOption.IGNORE_CASE)
        val fromSql = AppMigrations.sqlByEdge[2 to 3]!!.map { sql ->
            val m = regex.matchEntire(sql.trim())
            assertNotNull("عبارة ترحيل غير متوقعة أو غير آمنة: $sql", m)
            val g = m!!.groupValues
            ColDef(
                table = g[1],
                column = g[2],
                affinity = g[3].uppercase(),
                default = g.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("'")) it else it.toLongOrNull()?.toString() ?: it }
                // ملاحظة: 0 و0.0 يمثلان نفس القيمة الافتراضية في SQLite
            )
        }.map {
            // توحيد الأرقام الافتراضية كما تعرضها SQLite (0.0 → 0)
            it.copy(default = it.default?.toDoubleOrNull()?.let { d -> if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString() } ?: it.default)
        }.toSet()

        val expectedAdded = added.map {
            it.copy(default = it.default?.toDoubleOrNull()?.let { d -> if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString() } ?: it.default)
        }.toSet()
        assertEquals("عبارات SQL_2_3 لا تطابق الفارق بين 2.json و3.json", expectedAdded, fromSql)
    }

    @Test
    fun migrationRegistryIsNonDestructiveAndConsistentWithSchemas() {
        // Registry: السلسلة تبدأ من 2 (أقدم مخطط محفوظ) وتنتهي عند أحدث إصدار
        val schemaVersions = schemaDir().listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.mapNotNull { it.name.removeSuffix(".json").toIntOrNull() }?.sorted().orEmpty()
        assertTrue("لا توجد مخططات مُصدَّرة", schemaVersions.isNotEmpty())
        assertEquals("أحدث مخطط مُصدَّر يجب أن يكون 3", 3, schemaVersions.last())
        assertEquals("يجب أن يكون 2.json محفوظاً لاختبار الترقية من الإصدار السابق", true, schemaVersions.contains(2))

        val edges = AppMigrations.ALL.map { it.startVersion to it.endVersion }
        assertTrue("يجب تسجيل ترحيل 2→3 على الأقل", edges.contains(2 to 3))
        assertEquals("خريطة SQL يجب أن تطابق قائمة الترحيلات", edges.toSet(), AppMigrations.sqlByEdge.keys)
        assertEquals("كل ترحيل يجب أن يلي الآخر بلا فجوات", schemaVersions.zipWithNext().toSet(), edges.filter { (a, b) -> a in schemaVersions && b in schemaVersions }.toSet())

        val minSchema = schemaVersions.first()
        var cur = minSchema
        val chain = AppMigrations.sqlByEdge.keys.associateBy { it.first }
        while (cur < schemaVersions.last()) {
            val edge = chain[cur] ?: error("لا يوجد ترحيل مسجّل للإصدار $cur")
            cur = edge.second
        }
        assertEquals(schemaVersions.last(), cur)

        // كل العبارات إضافية آمنة (ALTER TABLE ADD COLUMN) ولا حذف/إسقاط/تعديل مدمر
        AppMigrations.sqlByEdge.values.flatten().forEach { sql ->
            val normalized = sql.trim().uppercase()
            assertTrue("ترحيل غير آمن: $sql", normalized.startsWith("ALTER TABLE ") && normalized.contains(" ADD COLUMN "))
            assertFalse("ترحيل مدمّر: $sql", normalized.contains("DROP ") || normalized.contains("DELETE ") || normalized.contains("TRUNCATE"))
        }

        // لا يوجد ترحيل مدمّر مُفعّل في AppDatabase
        val candidates = listOf(
            File("src/main/java/com/ainucleus/studio/data/db/AppDatabase.kt"),
            File("app/src/main/java/com/ainucleus/studio/data/db/AppDatabase.kt")
        )
        val source = candidates.firstOrNull { it.isFile }?.readText(Charsets.UTF_8)
        if (source != null) {
            assertFalse("يجب عدم استخدام fallbackToDestructiveMigration", source.contains("fallbackToDestructiveMigration"))
            assertTrue("يجب ربط الترحيلات الصريحة addMigrations(*AppMigrations.ALL)", source.contains("addMigrations(*AppMigrations.ALL)"))
            val declared = Regex("""version\s*=\s*(\d+)""").find(source)?.groupValues?.get(1)?.toIntOrNull()
            assertEquals("إصدار @Database يجب أن يطابق أحدث مخطط مُصدَّر", schemaVersions.last(), declared)
        }
    }

    @Test
    fun migrationHandlesEmptyV2DatabaseAndNulls() {
        connect().use { conn ->
            conn.buildFromSchema(schema(2))
            conn.applyEdge(2, 3)
            assertSchemaMatches(conn, schema(3))
            assertEquals(0, conn.query("SELECT COUNT(*) FROM models") { it.getInt(1) }.single())
            assertEquals(0, conn.query("SELECT COUNT(*) FROM model_versions") { it.getInt(1) }.single())
            assertEquals(0, conn.query("SELECT COUNT(*) FROM evaluations") { it.getInt(1) }.single())
        }
    }
}
