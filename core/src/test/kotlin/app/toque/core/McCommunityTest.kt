package app.toque.core

import app.toque.core.companion.CatalogChipWire
import app.toque.core.companion.CatalogFilter
import app.toque.core.companion.CatalogQuery
import app.toque.core.json.Json
import app.toque.core.recipes.ChipSelection
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.McOnline
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeChip
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeFilter
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.SearchWords
import app.toque.core.recipes.UserRecipes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** MC members and toqueapp.org contributors are distinct origins; all recipes here are invented. */
class McCommunityTest {
    private fun catalogue(): List<Recipe> {
        val base = Recipe("web-1", "Kartoffelsuppe", category = "Suppen", totalMinutes = 20,
            ingredients = listOf(IngredientGroup(items = listOf(Ingredient(name = "Kartoffel")))))
        return listOf(
            base,
            base.copy(id = "web-2", title = "Kartoffelsuppe Mitglied", favorite = true, isCommunity = true),
            base.copy(id = "web-3", title = "Kartoffelsuppe Langsam", totalMinutes = 50, isCommunity = true),
            base.copy(id = "toqueapp-7", title = "Kartoffelsuppe Nachbar", source = RecipeSource.COMMUNITY),
            base.copy(id = "perso-suppe", title = "Kartoffelsuppe Eigen", source = RecipeSource.USER),
            base.copy(id = "mealie-suppe", title = "Kartoffelsuppe Mealie", source = RecipeSource.MEALIE),
        )
    }

    @Test fun legacyFilesDefaultToFalseAndCommunityMetadataSurvivesModernRecipeRoundTrips() {
        for (source in RecipeSource.values()) {
            val legacy = RecipeCodec.decode("""{"id":"old","title":"Legacy recipe","source":"${source.name.lowercase()}"}""")!!
            assertEquals(source, legacy.source)
            assertFalse(legacy.isCommunity)
        }
        for (community in listOf(false, true)) {
            val recipe = Recipe("web-42", "Stored recipe", author = "Test author", language = "de-DE",
                servingUnit = "Gläser", devices = listOf("MC2.0"), isCommunity = community)
            assertEquals(community, RecipeCodec.toMap(recipe)["isCommunity"])
            assertEquals(recipe, RecipeCodec.decode(RecipeCodec.encode(recipe)))
            val (stored, bad) = RecipeCodec.decodeFile(RecipeCodec.encodeFile(listOf(recipe)), RecipeSource.IMPORTED)
            assertEquals(0, bad)
            assertEquals(listOf(recipe), stored)
        }
    }

    @Test fun explicitApiMemberSourceAloneMarksMcCommunityAndScoreUpdatesRetainIt() {
        fun parse(source: Any?, includeSource: Boolean = true): Recipe {
            val raw = linkedMapOf<String, Any?>("id" to 42, "name" to "Invented recipe",
                "author" to mapOf("name" to "A community-looking author"),
                "thumbnail" to mapOf("landscape" to "https://mc-web-user-content-cdn.tecpal.com/image_thumbnail.jpg"))
            if (includeSource) raw["source"] = source
            return McOnline.parseRecipe(Json.write(mapOf("data" to mapOf("recipe" to raw))))!!
        }
        val member = parse("member")
        assertTrue(member.isCommunity)
        assertEquals("web-42", member.id)
        assertEquals(RecipeSource.IMPORTED, member.source)
        val updated = McOnline.withScore(member, McOnline.Entry(42, "", "", "New author", 4.5, 7))
        assertTrue(updated.isCommunity)
        assertEquals("New author", updated.author)
        for (source in listOf(null, "official", "community", "unknown", "Member", " member ", true, 1)) {
            assertFalse("source=$source", parse(source).isCommunity)
        }
        assertFalse(parse(null, includeSource = false).isCommunity)
    }

    @Test fun personalCopiesAndImportsDoNotRetainTheOriginalMcOriginFlag() {
        val member = catalogue().first { it.isCommunity }
        for (personal in listOf(UserRecipes.copyOf(member, now = 1_800_000_000_000L), UserRecipes.imported(member))) {
            assertEquals(RecipeSource.USER, personal.source)
            assertFalse(personal.isCommunity)
            assertFalse(personal.id.startsWith("web-"))
        }
    }

    @Test fun communityFilterWorksInFastAndFullIndexesAndAfterMetadataChanges() {
        val recipes = catalogue().map { RecipeCodec.decode(RecipeCodec.encode(it))!! }
        val words = recipes.map { SearchWords.of(it) }
        val filter = RecipeFilter(communityOnly = true)
        val expected = setOf("web-2", "web-3")
        for (index in listOf(SearchIndex(recipes), SearchIndex.of(words, false), SearchIndex.of(words, true))) {
            assertEquals(expected, index.entries.filter { it.isCommunity }.map { it.id }.toSet())
            for (query in listOf("", "Kartoffelsuppe", "Kartoffelsupe")) {
                assertEquals(query, expected, index.search(query, filter, Int.MAX_VALUE).map { it.entry.id }.toSet())
            }
            assertEquals(recipes.size, index.search("", limit = Int.MAX_VALUE).size)
        }
        val full = SearchIndex.of(words, true)
        assertEquals(expected, full.withIngredients(listOf("Kartoffel"), filter).map { it.entry.id }.toSet())
        val combined = filter.copy(category = "Suppen", favoritesOnly = true, maxMinutes = 30)
        assertEquals(listOf("web-2"), full.search("Kartoffelsuppe", combined, Int.MAX_VALUE).map { it.entry.id })
        assertEquals(listOf("web-2"), full.withIngredients(listOf("Kartoffel"), combined).map { it.entry.id })
        assertTrue(full.search("", filter.copy(source = RecipeSource.COMMUNITY), Int.MAX_VALUE).isEmpty())
        for (source in RecipeSource.values().filter { it != RecipeSource.IMPORTED }) {
            val foreign = SearchIndex(listOf(recipes.first().copy(source = source, isCommunity = true)))
            assertTrue("A stale MC flag must not change origin $source", foreign.search("", filter, Int.MAX_VALUE).isEmpty())
            assertTrue(foreign.withIngredients(listOf("Kartoffel"), filter).isEmpty())
        }
        val changed = full.withChanges(listOf(SearchWords.of(recipes.first().copy(isCommunity = true))), emptyList())
        assertEquals(expected + "web-1", changed.search("", filter, Int.MAX_VALUE).map { it.entry.id }.toSet())
        assertFalse(full.entry("web-1")!!.isCommunity)
    }

    @Test fun mcChipStateAndWireAreDistinctFromOtherCommunitySources() {
        val index = SearchIndex(catalogue())
        val chip = RecipeChip.MC_COMMUNITY
        assertEquals("mc-community", chip.key)
        assertEquals(RecipeChip.Kind.MC_COMMUNITY, RecipeChip.Kind.of(chip.key))
        assertEquals(chip, CatalogChipWire.of(chip).toChip())
        assertEquals(chip, CatalogQuery(filter = CatalogFilter.of(chip)).chip)
        assertEquals(setOf("web-2", "web-3"), RecipeChip.select(index, chip, "").map { it.entry.id }.toSet())
        assertEquals(listOf("toqueapp-7"), RecipeChip.select(index, RecipeChip.COMMUNITY, "").map { it.entry.id })
        val selected = ChipSelection.of(chip)
        assertTrue(selected.mcCommunity && selected.hasFilters && selected.isOn(chip))
        assertFalse(selected.isAll)
        assertTrue(selected.filter.communityOnly)
        assertFalse(selected.community || selected.user || selected.mealie)
        assertEquals(selected, ChipSelection.of(RecipeChip(RecipeChip.Kind.of(chip.key)!!)))
        val combined = selected.tap(RecipeChip.category("Suppen")).tap(RecipeChip.FAVORITES).tap(RecipeChip.QUICK)
        assertEquals(listOf("web-2"), combined.select(index, "Kartoffelsuppe").map { it.entry.id })
        assertEquals(listOf("web-2"), combined.select(index, "Kartoffel,").map { it.entry.id })
        for (other in listOf(RecipeChip.USER, RecipeChip.COMMUNITY, RecipeChip.MEALIE)) {
            assertFalse(combined.tap(other).mcCommunity)
            assertTrue(combined.tap(other).isOn(other))
            assertFalse(ChipSelection.of(other).tap(chip).isOn(other))
            assertTrue(ChipSelection.of(other).tap(chip).mcCommunity)
        }
        assertTrue(selected.tap(chip).isAll)
        assertTrue(selected.tap(RecipeChip.ALL).isAll)
    }

    @Test fun chipVisibilityAndUsageViewsKeepTheirExistingSemantics() {
        val index = SearchIndex(catalogue())
        assertEquals(listOf(RecipeChip.ALL, RecipeChip.MC_COMMUNITY), RecipeChip.list(index).take(2))
        val withoutMembers = SearchIndex(catalogue().filterNot { it.isCommunity })
        assertFalse(RecipeChip.MC_COMMUNITY in RecipeChip.list(withoutMembers))
        assertTrue(RecipeChip.MC_COMMUNITY in ChipSelection.of(RecipeChip.MC_COMMUNITY).chips(withoutMembers))
        val recent = listOf("toqueapp-7", "web-3", "perso-suppe", "web-2", "mealie-suppe")
        val frequent = listOf("web-2", "web-1", "toqueapp-7")
        val selected = ChipSelection.of(RecipeChip.MC_COMMUNITY)
        val rec = selected.tap(RecipeChip.RECENT)
        assertFalse(rec.mcCommunity)
        assertEquals(recent, rec.select(index, "", recentIds = { recent }).map { it.entry.id })
        assertEquals(recent, rec.select(index, "Kartoffelsuppe", recentIds = { recent }).map { it.entry.id })
        assertEquals(frequent, selected.tap(RecipeChip.FREQUENT).select(index, "", frequentIds = { frequent }).map { it.entry.id })
        assertEquals(setOf("web-2", "web-3"), rec.tap(RecipeChip.MC_COMMUNITY).select(index, "").map { it.entry.id }.toSet())
    }
}
