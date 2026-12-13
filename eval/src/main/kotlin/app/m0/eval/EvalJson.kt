package app.m0.eval

import app.m0.extract.model.EntityType
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/** Reads `manifest.json` and `queries.json`. Every error names the document or query id. */
object EvalJson {

    private val ID_PATTERN = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val ROUTES = setOf("EXACT", "LOOKUP", "VAGUE")

    fun parseManifest(json: String): Manifest {
        val root = parseObject(json, "manifest")
        val version = root.intOrNull("version") ?: 1
        val documents = root.arrayOrEmpty("documents").mapIndexed { index, element ->
            parseDocument(element.asObjectOrFail("documents[$index]"), index)
        }
        if (documents.isEmpty()) throw EvalFormatException("manifest has no documents")
        documents.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()?.let {
            throw EvalFormatException("manifest: duplicate document id '$it'")
        }
        return Manifest(version, documents)
    }

    fun parseQueries(json: String, manifest: Manifest): QuerySet {
        val root = parseObject(json, "queries")
        val version = root.intOrNull("version") ?: 1
        val queries = root.arrayOrEmpty("queries").mapIndexed { index, element ->
            parseQuery(element.asObjectOrFail("queries[$index]"), index, manifest)
        }
        if (queries.isEmpty()) throw EvalFormatException("queries file has no queries")
        queries.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()?.let {
            throw EvalFormatException("queries: duplicate query id '$it'")
        }
        return QuerySet(version, queries)
    }

    /** Reads an earlier `latest.json` for the regression diff. A report this build did not write is rejected. */
    fun parsePrevious(json: String): PreviousRun {
        val root = parseObject(json, "previous report")
        val metrics = buildMap {
            root.arrayOrEmpty("metrics").forEach { element ->
                val metric = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val key = metric.stringOrNull("key") ?: return@forEach
                metric.doubleOrNull("value")?.let { put(key, it) }
            }
        }
        val queryPass = buildMap {
            root.arrayOrEmpty("queries").forEach { element ->
                val query = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val id = query.stringOrNull("id") ?: return@forEach
                query.booleanOrNull("pass")?.let { put(id, it) }
            }
        }
        return PreviousRun(root.stringOrNull("runAt"), metrics, queryPass)
    }

    private fun parseDocument(obj: JsonObject, index: Int): EvalDocument {
        val id = obj.stringOrNull("id")?.trim().orEmpty()
        if (!ID_PATTERN.matches(id)) throw EvalFormatException("documents[$index]: 'id' must match ${ID_PATTERN.pattern}")
        val file = obj.stringOrNull("file")?.trim()?.takeIf { it.isNotEmpty() }
        val memory = obj.stringOrNull("memory")?.trim()?.takeIf { it.isNotEmpty() }
        if ((file == null) == (memory == null)) {
            throw EvalFormatException("document '$id': give exactly one of 'file' or 'memory'")
        }
        if (file != null && (file.startsWith("/") || file.startsWith("\\") || ".." in file.split('/', '\\'))) {
            throw EvalFormatException("document '$id': 'file' must be a relative path inside the corpus")
        }
        val entities = obj.arrayOrEmpty("entities").mapIndexed { i, element ->
            val entity = element.asObjectOrFail("document '$id' entities[$i]")
            val typeName = entity.stringOrNull("type")?.trim().orEmpty()
            val type = EntityType.entries.firstOrNull { it.dbKey == typeName.uppercase() }
                ?: throw EvalFormatException("document '$id' entities[$i]: unknown type '$typeName'")
            if (type == EntityType.QR) {
                throw EvalFormatException("document '$id' entities[$i]: QR codes are not entities; query them with expect.qr")
            }
            val value = entity.stringOrNull("value")?.trim().orEmpty()
            if (value.isEmpty()) throw EvalFormatException("document '$id' entities[$i]: 'value' is empty")
            ExpectedEntity(type, value)
        }
        return EvalDocument(
            id = id,
            kind = if (file != null) DocKind.FILE else DocKind.MEMORY,
            file = file,
            text = memory,
            category = obj.stringOrNull("category"),
            bucket = obj.stringOrNull("bucket"),
            entities = entities
        )
    }

    private fun parseQuery(obj: JsonObject, index: Int, manifest: Manifest): EvalQuery {
        val id = obj.stringOrNull("id")?.trim().orEmpty()
        if (!ID_PATTERN.matches(id)) throw EvalFormatException("queries[$index]: 'id' must match ${ID_PATTERN.pattern}")
        val sectionKey = obj.stringOrNull("section").orEmpty()
        val section = Section.fromKey(sectionKey)
            ?: throw EvalFormatException("query '$id': unknown section '$sectionKey' (${Section.entries.joinToString { it.key }})")
        val text = obj.stringOrNull("query")?.trim().orEmpty()
        if (text.isEmpty()) throw EvalFormatException("query '$id': 'query' is empty")
        val route = obj.stringOrNull("route")?.trim()?.uppercase().orEmpty()
        if (route !in ROUTES) throw EvalFormatException("query '$id': 'route' must be one of $ROUTES")
        val stateKey = obj.stringOrNull("state").orEmpty()
        val state = AnswerState.fromKey(stateKey)
            ?: throw EvalFormatException("query '$id': unknown state '$stateKey' (found, ambiguous, not_found)")

        val expectObject = obj.objectOrNull("expect") ?: JsonObject()
        val expect = Expect(
            value = expectObject.stringOrNull("value")?.let(Identifiers::normalizeExpected),
            valueContains = expectObject.stringOrNull("valueContains"),
            document = expectObject.stringOrNull("document"),
            documents = expectObject.stringList("documents"),
            page = expectObject.intOrNull("page"),
            qr = expectObject.booleanOrNull("qr") ?: false,
            forbidDocuments = expectObject.stringList("forbidDocuments"),
            forbidValues = expectObject.stringList("forbidValues").map(Identifiers::normalizeExpected),
            minDocuments = expectObject.intOrNull("minDocuments"),
            minFileTypes = expectObject.intOrNull("minFileTypes")
        )
        (expect.expectedDocuments + expect.forbidDocuments).firstOrNull { it !in manifest.byId }?.let {
            throw EvalFormatException("query '$id': unknown document id '$it'")
        }

        fun need(condition: Boolean, what: String) {
            if (!condition) throw EvalFormatException("query '$id' (${section.key}): $what")
        }
        when (section) {
            Section.EXACT, Section.HISTORY -> need(expect.value != null, "'expect.value' is required")
            Section.OBJECT, Section.PROVENANCE, Section.TYPED_MEMORY ->
                need(expect.expectedDocuments.isNotEmpty(), "'expect.document' or 'expect.documents' is required")
            Section.CROSS_SOURCE -> need(expect.expectedDocuments.isNotEmpty(), "'expect.documents' is required")
            Section.MUST_NOT -> need(state == AnswerState.NOT_FOUND, "'state' must be not_found")
        }
        if (state == AnswerState.NOT_FOUND) {
            need(section == Section.MUST_NOT, "state not_found belongs in section must_not")
        }
        return EvalQuery(id, section, text, route, state, expect)
    }

    // ---- JSON helpers ------------------------------------------------------------------------

    internal fun parseObject(json: String, what: String): JsonObject = try {
        JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
            ?: throw EvalFormatException("$what: top level must be a JSON object")
    } catch (error: JsonParseException) {
        throw EvalFormatException("$what: not valid JSON (${error.javaClass.simpleName})")
    }

    private fun JsonElement.asObjectOrFail(where: String): JsonObject =
        if (isJsonObject) asJsonObject else throw EvalFormatException("$where must be an object")

    internal fun JsonObject.stringOrNull(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString

    internal fun JsonObject.intOrNull(name: String): Int? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt

    internal fun JsonObject.doubleOrNull(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble

    internal fun JsonObject.booleanOrNull(name: String): Boolean? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    internal fun JsonObject.objectOrNull(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    internal fun JsonObject.arrayOrEmpty(name: String): JsonArray =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()

    internal fun JsonObject.stringList(name: String): List<String> =
        arrayOrEmpty(name).mapNotNull { element -> element.takeIf { it.isJsonPrimitive }?.asString }
}
