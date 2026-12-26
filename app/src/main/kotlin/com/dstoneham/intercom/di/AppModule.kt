package com.dstoneham.intercom.di

import android.content.Context
import com.dstoneham.intercom.audio.AudioEngine
import com.dstoneham.intercom.core.AudioEnginePort
import com.dstoneham.intercom.core.IntercomController
import com.dstoneham.intercom.core.LinkManagerPort
import com.dstoneham.intercom.core.PairRepository
import com.dstoneham.intercom.core.SettingsStore
import com.dstoneham.intercom.link.LinkManager
import com.dstoneham.intercom.link.PairStore
import com.dstoneham.intercom.link.PairingManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun providePairStore(@ApplicationContext context: Context): PairStore = PairStore(context)

    @Provides
    @Singleton
    fun provideLinkManager(@ApplicationContext context: Context, pairStore: PairStore): LinkManager =
        LinkManager(context, pairStore)

    @Provides
    @Singleton
    fun provideAudioEngine(@ApplicationContext context: Context): AudioEngine = AudioEngine(context)

    @Provides
    @Singleton
    fun provideSettingsStore(@ApplicationContext context: Context): SettingsStore = SettingsStore(context)

    @Provides
    @Singleton
    fun providePairRepository(pairStore: PairStore): PairRepository = PairRepository(pairStore)

    @Provides
    fun providePairingManager(@ApplicationContext context: Context, pairStore: PairStore): PairingManager =
        PairingManager(context, pairStore)

    @Provides
    @Singleton
    fun provideIntercomController(
        linkManager: LinkManager,
        audioEngine: AudioEngine,
        settings: SettingsStore,
        pairRepository: PairRepository,
    ): IntercomController = IntercomController(
        link = LinkManagerPort(linkManager),
        audio = AudioEnginePort(audioEngine),
        settings = settings,
        peerName = pairRepository.peerName,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )
}
