package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [AgentSlotEntity::class, ChatMessageEntity::class],
    version = 1,
    exportSchema = false
)
abstract class HermesDatabase : RoomDatabase() {
    abstract fun agentSlotDao(): AgentSlotDao
    abstract fun chatMessageDao(): ChatMessageDao

    companion object {
        const val MAX_AGENT_SLOTS = 7

        fun build(context: Context): HermesDatabase {
            lateinit var instance: HermesDatabase
            instance = Room.databaseBuilder(
                context.applicationContext,
                HermesDatabase::class.java,
                "hermes_mesh.db"
            )
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        CoroutineScope(Dispatchers.IO).launch {
                            val defaults = (1..MAX_AGENT_SLOTS).map { slot ->
                                AgentSlotEntity(
                                    slotIndex = slot,
                                    nickname = "",
                                    tailscaleIp = "",
                                    modelName = "upstage/solar-mini4:free",
                                    colorIndex = (slot - 1) % 7
                                )
                            }
                            instance.agentSlotDao().insertInitialSlots(defaults)
                        }
                    }
                })
                .build()
            return instance
        }
    }
}
