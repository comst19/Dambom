package com.comst19.dambom.feature.library.appfunctions

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import com.comst19.dambom.core.domain.repository.DownloadRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
@AndroidEntryPoint
@AppFunctionServiceEntryPoint(
    serviceName = "LibraryAppFunctionService",
    appFunctionXmlFileName = "library_app_function_service",
)
abstract class BaseLibraryAppFunctionService : AppFunctionService() {
    @Inject
    internal lateinit var downloadRepository: DownloadRepository

    /**
     * Find videos saved in the regular Dambom library by title. Private videos are excluded.
     *
     * @param query A non-blank part of the video title. Matching ignores case and surrounding whitespace.
     * @return Up to 20 matching video titles, or an empty list when no title matches.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchSavedVideos(query: String): List<String> =
        withContext(Dispatchers.IO) {
            val titleQuery = query.trim()
            if (titleQuery.isEmpty()) {
                throw AppFunctionInvalidArgumentException("Enter part of a video title.")
            }

            downloadRepository.completedDownloads
                .first()
                .asSequence()
                .filter { it.localFilePath != null && it.title.contains(titleQuery, ignoreCase = true) }
                .take(MAX_SEARCH_RESULTS)
                .map { it.title }
                .toList()
        }
}

private const val MAX_SEARCH_RESULTS = 20
