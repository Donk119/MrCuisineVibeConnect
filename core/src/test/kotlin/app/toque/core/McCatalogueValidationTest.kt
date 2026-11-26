package app.toque.core

import app.toque.core.json.Json
import app.toque.core.recipes.McOnline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Incomplete API responses must abort synchronization instead of becoming a pruning snapshot. */
class McCatalogueValidationTest {
    private fun pageData(total: Int = 2, size: Int = 100, page: Int = 1, pages: Int = 1,
        rows: List<Any?> = listOf(mapOf("id" to 1, "name" to "First"), mapOf("id" to 2, "name" to "Second")),
    ): MutableMap<String, Any?> = linkedMapOf("total" to total, "pageSize" to size, "currentPage" to page,
        "totalPage" to pages, "resultNo" to rows.size, "recipes" to rows)

    private fun response(data: Map<String, Any?> = pageData(), code: Any? = 0) = Json.write(mapOf("code" to code, "data" to data))

    private fun rejects(json: String) {
        try {
            McOnline.parsePage(json)
            fail("Invalid catalogue page was accepted: $json")
        } catch (_: Exception) {
            // Parse/schema errors abort before the app can prune an incomplete snapshot.
        }
    }

    @Test fun feedsAreExplicitlySelectedAndRetainTheRobotFilter() {
        assertEquals(listOf(McOnline.CatalogueSource.OFFICIAL), McOnline.sources(false))
        assertEquals(listOf(McOnline.CatalogueSource.OFFICIAL, McOnline.CatalogueSource.MEMBER), McOnline.sources(true))
        assertEquals(listOf(McOnline.CatalogueSource.OFFICIAL), McOnline.sources(false))
        val base = "${McOnline.API}/api/v2/recipes/page/2/size/100?filters%5BdeviceTypes%5D%5B%5D="
        val source = "&filters%5Bsource%5D%5B%5D="
        assertEquals(base + "MC2.0" + source + "official", McOnline.listUrl(2))
        assertEquals(base + "MC2.0" + source + "member", McOnline.listUrl(2, source = McOnline.CatalogueSource.MEMBER))
        assertEquals(base + "MC3.0" + source + "member", McOnline.listUrl(2, device = "MC3.0", source = McOnline.CatalogueSource.MEMBER))
    }

    @Test fun completeFirstLastAndExplicitlyEmptyPagesAreAccepted() {
        val first = McOnline.parsePage(response(pageData(total = 3, size = 2, pages = 2)))
        assertEquals(3, first.total)
        assertEquals(2, first.totalPages)
        assertEquals(1, first.currentPage)
        val last = McOnline.parsePage(response(pageData(total = 3, size = 2, page = 2, pages = 2,
            rows = listOf(mapOf("id" to "3", "name" to "Last", "translationId" to 30, "language" to "de-DE")))))
        assertEquals(2, last.currentPage)
        assertEquals(3L, last.entries.single().apiId)
        assertEquals(30L, last.entries.single().translationId)
        assertEquals("de-DE", last.entries.single().language)
        for (pages in listOf(0, 1)) {
            val empty = McOnline.parsePage(response(pageData(total = 0, pages = pages, rows = emptyList())))
            assertEquals(0, empty.total)
            assertEquals(1, empty.totalPages)
            assertTrue(empty.entries.isEmpty())
        }
    }

    @Test fun apiErrorsAndMissingSchemaCannotBecomeEmptyCatalogues() {
        for (json in listOf("{}", "[]", "null", "{", response(code = 1), response(code = null),
            """{"code":0,"data":null}""", """{"code":0,"data":[]}""",
            response(pageData().apply { remove("recipes") }), response(pageData().apply { this["recipes"] = null }),
            response(pageData().apply { this["recipes"] = mapOf("id" to 1) }))) rejects(json)
        for (field in listOf("total", "pageSize", "currentPage", "totalPage")) rejects(response(pageData().apply { remove(field) }))
    }

    @Test fun partialAndInconsistentPageMetadataIsRejected() {
        for (data in listOf(
            pageData(total = 3),
            pageData(total = 3, size = 2, page = 2, pages = 2),
            pageData().apply { this["resultNo"] = 1 },
            pageData().apply { this["total"] = 2.5 },
            pageData(total = -1), pageData(size = 0), pageData(size = 101),
            pageData(page = 0), pageData(page = 2), pageData(pages = 2),
            pageData(total = 100001, pages = 1001),
            pageData(total = 0, pages = 2, rows = emptyList()),
        )) rejects(response(data))
    }

    @Test fun invalidOrDuplicateRecipeRowsCannotBeSilentlySkipped() {
        val invalid = listOf(null, "not an object", emptyMap<String, Any?>(),
            mapOf("id" to 0, "name" to "Zero"), mapOf("id" to -1, "name" to "Negative"),
            mapOf("id" to 1.5, "name" to "Fraction"), mapOf("id" to "invalid", "name" to "Invalid"),
            mapOf("id" to 1, "name" to " "), mapOf("id" to 1, "name" to 123))
        for (row in invalid) rejects(response(pageData(total = 1, rows = listOf(row))))
        rejects(response(pageData(rows = listOf(mapOf("id" to 1, "name" to "First"), mapOf("id" to "1", "name" to "Duplicate")))))
    }
}
