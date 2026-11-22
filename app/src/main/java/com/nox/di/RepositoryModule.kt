package com.nox.di

import com.nox.feature.settings.domain.repository.AIProviderRepository
import com.nox.feature.settings.data.repository.AIProviderRepositoryImpl
import com.nox.feature.credentials.domain.repository.CredentialRepository
import com.nox.feature.credentials.data.repository.FileCredentialRepository
import com.nox.feature.settings.data.repository.KeyRotationState
import com.nox.feature.settings.data.repository.KeyRotationStateStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindAIProviderRepository(
        aiProviderRepositoryImpl: AIProviderRepositoryImpl
    ): AIProviderRepository

    @Binds
    @Singleton
    abstract fun bindCredentialRepository(
        fileCredentialRepository: FileCredentialRepository
    ): CredentialRepository

    @Binds
    @Singleton
    abstract fun bindKeyRotationState(
        keyRotationStateStore: KeyRotationStateStore
    ): KeyRotationState
}
