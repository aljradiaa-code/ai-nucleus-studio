package com.ainucleus.studio.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * ترحيلات قاعدة البيانات الصريحة (بدون أي ترحيل مدمّر).
 *
 * كل ترحيل يُعرَّف هنا كقائمة عبارات SQL ثابتة:
 *  - يستخدمها Room فعلياً عبر [Migration.migrate] عند ترقية قاعدة المستخدم.
 *  - وتُستخدم نفس العبارات حرفياً في اختبارات JVM (`DatabaseMigrationTest`) عبر sqlite-jdbc
 *    لمقارنة المخطط الناتج مع ملف المخطط المُصدَّر `schemas/.../N.json` والتحقق من حفظ البيانات.
 *
 * إضافة مخطط جديد مستقبلاً: أضف `SQL_N_N1` و`MIGRATION_N_N1` إلى [ALL] وارفع إصدار [AppDatabase].
 */
object AppMigrations {

    /** ترحيل 2 → 3: أعمدة التحقق من السلامة المنظّمة (v3.3). */
    val SQL_2_3: List<String> = listOf(
        "ALTER TABLE models ADD COLUMN lastVerifiedAt INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE model_versions ADD COLUMN sizeBytes INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE model_versions ADD COLUMN lastVerifiedAt INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE evaluations ADD COLUMN f1Score REAL NOT NULL DEFAULT 0"
    )

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            SQL_2_3.forEach { sql -> db.execSQL(sql) }
        }
    }

    /** كل الترحيلات المتسلسلة المطلوبة لدعم الترقية من أي إصدار سابق مدعوم. */
    val ALL: Array<Migration> = arrayOf(MIGRATION_2_3)

    /** خريطة (من → إلى) لعبارات SQL — تستخدمها الاختبارات للتحقق من تطابق كل ترحيل. */
    val sqlByEdge: Map<Pair<Int, Int>, List<String>> = mapOf(
        (2 to 3) to SQL_2_3
    )
}
