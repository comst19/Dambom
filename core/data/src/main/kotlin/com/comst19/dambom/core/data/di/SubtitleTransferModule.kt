package com.comst19.dambom.core.data.di

import com.comst19.dambom.core.common.net.GemmaModelTransfer
import com.comst19.dambom.core.data.subtitle.OkHttpGemmaModelTransfer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SubtitleTransferModule {
    @Binds
    @Singleton
    internal abstract fun bindGemmaModelTransfer(implementation: OkHttpGemmaModelTransfer): GemmaModelTransfer
}
