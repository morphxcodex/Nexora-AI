package com.velox.ai.di

import android.content.Context
import androidx.room.Room
import com.velox.ai.data.local.AppDatabase
import com.velox.ai.data.local.ChatMessageDao
import com.velox.ai.data.local.LiveSessionDao
import com.velox.ai.data.local.WorkflowDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Supplies the Room database and its DAOs. Everything else uses @Inject constructors.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "velox.db")
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .fallbackToDestructiveMigration(true)
            .build()

    @Provides
    fun provideChatMessageDao(db: AppDatabase): ChatMessageDao = db.chatMessageDao()

    @Provides
    fun provideWorkflowDao(db: AppDatabase): WorkflowDao = db.workflowDao()

    @Provides
    fun provideLiveSessionDao(db: AppDatabase): LiveSessionDao = db.liveSessionDao()
}
