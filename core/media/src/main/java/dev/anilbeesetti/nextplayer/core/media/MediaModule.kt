package dev.anilbeesetti.nextplayer.core.media

import dev.anilbeesetti.nextplayer.core.common.di.DispatchersModule
import dev.anilbeesetti.nextplayer.core.database.DatabaseModule
import dev.anilbeesetti.nextplayer.core.datastore.di.DataStoreModule
import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module

@Module(includes = [DatabaseModule::class, DataStoreModule::class, DispatchersModule::class])
@ComponentScan
class MediaModule
