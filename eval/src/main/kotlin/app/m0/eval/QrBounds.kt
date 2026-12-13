package app.m0.eval

import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * "Returns the cropped QR image" needs persisted bounds the preview can crop with. This checks the
 * bounds are present and describe a real rectangle; it does not decode the crop.
 */
object QrBounds {

    fun isUsable(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        val obj = try {
            JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject ?: return false
        } catch (_: JsonParseException) {
            return false
        }
        fun number(name: String): Double? =
            obj.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
        val left = number("left") ?: return false
        val top = number("top") ?: return false
        val right = number("right") ?: return false
        val bottom = number("bottom") ?: return false
        if (right <= left || bottom <= top) return false
        val normalized = obj.get("coordinateSpace")
            ?.takeIf { it.isJsonPrimitive }?.asString == "normalized_v1"
        return !normalized || listOf(left, top, right, bottom).all { it in 0.0..1.0 }
    }
}
