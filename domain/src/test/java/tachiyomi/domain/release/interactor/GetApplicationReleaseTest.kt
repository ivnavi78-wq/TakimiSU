package tachiyomi.domain.release.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.model.selectDevApk
import tachiyomi.domain.release.service.ReleaseService
import java.time.Instant

class GetApplicationReleaseTest {

    private lateinit var getApplicationRelease: GetApplicationRelease
    private lateinit var releaseService: ReleaseService
    private lateinit var preference: Preference<Long>

    @BeforeEach
    fun beforeEach() {
        val preferenceStore = mockk<PreferenceStore>()
        preference = mockk()
        every { preferenceStore.getLong(any(), any()) } returns preference
        releaseService = mockk()

        getApplicationRelease = GetApplicationRelease(releaseService, preferenceStore)
    }

    @Test
    fun `When has update but is preview expect new update`() = runTest {
        every { preference.get() } returns 0
        every { preference.set(any()) }.answers { }

        val releases = listOf(
            Release(
                "r2000",
                "info",
                "http://example.com/release_link",
                "http://example.com/release_link.apk",
            ),
        )

        coEvery { releaseService.releaseNotes(any()) } returns releases

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isPreview = true,
                commitCount = 1000,
                versionName = "",
                repository = "test",
            ),
        )

        // KMK: Don't cast, will throw exception if the result is different from expected
        result shouldBe GetApplicationRelease.Result.NewUpdate(releases.getLatest()!!)
    }

    @Test
    fun `When has update expect new update`() = runTest {
        every { preference.get() } returns 0
        every { preference.set(any()) }.answers { }

        val releases =
            listOf(
                Release(
                    "v2.0.0",
                    "info",
                    "http://example.com/release_link",
                    "http://example.com/release_link.apk",
                ),
            )

        coEvery { releaseService.releaseNotes(any()) } returns releases

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isPreview = false,
                commitCount = 0,
                versionName = "v1.0.0",
                repository = "test",
            ),
        )

        // KMK: Don't cast, will throw exception if the result is different from expected
        result shouldBe GetApplicationRelease.Result.NewUpdate(releases.getLatest()!!)
    }

    @Test
    fun `When has no update expect no new update`() = runTest {
        every { preference.get() } returns 0
        every { preference.set(any()) }.answers { }

        val releases = listOf(
            Release(
                "v1.0.0",
                "info",
                "http://example.com/release_link",
                "http://example.com/release_link.apk",
            ),
        )

        coEvery { releaseService.releaseNotes(any()) } returns releases

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isPreview = false,
                commitCount = 0,
                versionName = "v2.0.0",
                repository = "test",
            ),
        )

        result shouldBe GetApplicationRelease.Result.NoNewUpdate
    }

    @Test
    fun `When now is before two days expect no new update`() = runTest {
        every { preference.get() } returns Instant.now().toEpochMilli()
        every { preference.set(any()) }.answers { }

        val releases = listOf(
            Release(
                "v2.0.0",
                "info",
                "http://example.com/release_link",
                "http://example.com/release_link.apk",
            ),
        )

        coEvery { releaseService.releaseNotes(any()) } returns releases

        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isPreview = false,
                commitCount = 0,
                versionName = "v1.0.0",
                repository = "test",
            ),
        )

        coVerify(exactly = 0) { releaseService.latest(any()) }
        coVerify(exactly = 0) { releaseService.releaseNotes(any()) }
        result shouldBe GetApplicationRelease.Result.NoNewUpdate
    }

    @Test
    fun `Dev channel selects highest newer version code and ignores other channels`() = runTest {
        every { preference.get() } returns 0
        every { preference.set(any()) }.answers { }
        fun release(tag: String, draft: Boolean = false) = Release(
            tag,
            "info",
            "https://example.com/release",
            "https://example.com/update.apk",
            preRelease = true,
            draft = draft,
        )
        coEvery { releaseService.releaseNotes(any()) } returns listOf(
            release("takimi-dev-102"),
            release("takimi-dev-105"),
            release("takimi-dev-999", draft = true),
            release("v99.0.0"),
            release("r999"),
            release("takimi-dev-100"),
        )
        val result = getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isPreview = false,
                commitCount = 0,
                versionName = "1.14.2",
                repository = "test",
                devVersionCode = 100,
            ),
        )
        (result as GetApplicationRelease.Result.NewUpdate).release.version shouldBe "takimi-dev-105"
    }

    // KMK -->
    @Test
    fun `device ABI uses an exact candidate or an unambiguous universal APK`() {
        fun asset(abi: String) = "TakimiSU-dev-$abi.apk" to "https://example.invalid/$abi"
        val variants = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        val common = asset("universal")
        val assets = variants.map(::asset).reversed() + common + ("test.apk" to "wrong")
        for (abi in variants) selectDevApk(assets, listOf(abi)) shouldBe asset(abi).second
        selectDevApk(assets, listOf("arm64-v8a", "armeabi-v7a")) shouldBe asset("arm64-v8a").second
        selectDevApk(assets + asset("x86"), listOf("x86")) shouldBe common.second
        selectDevApk(assets, listOf("other")) shouldBe common.second
        selectDevApk(assets - common, listOf("other")) shouldBe null
        selectDevApk(listOf(asset("x86_64"), asset("x86-test")), listOf("x86")) shouldBe null
        selectDevApk(listOf("TakimiSU-dev-x86.apk" to ""), listOf("x86")) shouldBe null
    }

    @Test
    fun `manual check and notes agree on the newest installable test revision`() = runTest {
        every { preference.get() } returns Instant.now().toEpochMilli()
        every { preference.set(any()) }.answers { }
        val args = GetApplicationRelease.Arguments(false, false, 0, "1.14.2", "test", forceCheck = true, devVersionCode = 202)
        coEvery { releaseService.releaseNotes(any()) } returns listOf("202", "204", "203", "4294967296").map {
            Release("takimi-dev-$it", "", "", "$it.apk", preRelease = true)
        }
        val update = getApplicationRelease.await(args) as GetApplicationRelease.Result.NewUpdate
        val notes = getApplicationRelease.awaitReleaseNotes(args) as GetApplicationRelease.Result.NewUpdate
        update.release.version shouldBe "takimi-dev-204"
        update.release.downloadLink shouldBe notes.release.downloadLink
        getApplicationRelease.await(args.copy(devVersionCode = 204)) shouldBe GetApplicationRelease.Result.NoNewUpdate
    }
    // KMK <--

    @Test
    fun `Dev channel never offers equal or older version codes`() = runTest {
        every { preference.get() } returns 0
        every { preference.set(any()) }.answers { }
        coEvery { releaseService.releaseNotes(any()) } returns listOf(
            Release("takimi-dev-100", "", "", "", preRelease = true),
            Release("takimi-dev-99", "", "", "", preRelease = true),
            Release("v99.0.0", "", "", ""),
        )
        getApplicationRelease.await(
            GetApplicationRelease.Arguments(
                isFoss = false,
                isPreview = false,
                commitCount = 0,
                versionName = "1.14.2",
                repository = "test",
                devVersionCode = 100,
            ),
        ) shouldBe GetApplicationRelease.Result.NoNewUpdate
    }
}
