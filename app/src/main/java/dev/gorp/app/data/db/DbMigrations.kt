package dev.gorp.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库每一步升级。升 [GoRPDatabase] 的 version 时在这里加一步，并把 Room 生成的 app/schemas/…/N.json 一起提交；
 * DbMigrationTest 会按 schema 文件逐步跑迁移、核对表结构，漏一步或结构对不上就失败。
 * 不用 fallbackToDestructiveMigration：宁可打不开也不清库。
 */
internal object DbMigrations {
    /** 1 → 2：楼层加上重新生成的各版本。 */
    val SWIPES = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE messages ADD COLUMN swipes TEXT")
            db.execSQL("ALTER TABLE messages ADD COLUMN swipeId INTEGER NOT NULL DEFAULT 0")
        }
    }

    val ALL: List<Migration> = listOf(SWIPES)
}
