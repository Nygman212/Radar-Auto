package com.example.service

import java.util.Locale

enum class RouteBadgeKind {
    INTERSTATE,
    US_HIGHWAY,
    STATE_ROUTE,
    COUNTY_ROUTE,
    PARKWAY_ALIAS,
    TOLL_ROAD,
    CANADA_PROVINCIAL,
    CANADA_TRANS_CANADA,
    TUNNEL_CROSSING,
    BRIDGE_CROSSING
}

data class RouteBadgeToken(
    val badgeId: String,
    val kind: RouteBadgeKind,
    val jurisdictionCode: String?,
    val routeNumber: String?,
    val direction: String?,
    val plainPrefix: String
)

sealed class RoadRenderToken {
    data class Text(val text: String) : RoadRenderToken()
    data class Badge(val badge: RouteBadgeToken) : RoadRenderToken()
}

data class FormattedRoadDisplay(
    val plainText: String,
    val tokens: List<RoadRenderToken>,
    val badges: List<RouteBadgeToken>
)

/**
 * Pure-JVM road display formatter supporting US & Canadian route shield tokenization,
 * 13 Tri-State crossing aliases (`[TNL]` / `[BRG]`), permanent Cuomo/MCB -> Tappan Zee Bridge
 * normalization, deterministic whole-word abbreviations, and Two-Tier ordering (`BUG-05`).
 *
 * Numbers are NEVER embedded inside [RouteBadgeToken] bitmaps — they are always emitted in the
 * immediately following [RoadRenderToken.Text] token (e.g., `[CH] 153`, `[I] 287 E`).
 */
object UniversalRoadFormatter {

    const val MAX_CONCURRENT_SHIELDS: Int = 2

    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val SEGMENT_SPLIT_REGEX =
        Regex("""\s*[•|;]\s*|/\s*(?!\d)|(?<!\d)\s*/|\s+/\s+|\s+[–—-]\s+""")
    private val PARENTHETICAL_SEGMENT_REGEX =
        Regex("""^(.+?)\s*\(([^()]+)\)\s*$""")
    private val INLINE_PARENTHETICAL_REGEX =
        Regex("""\(([^()]+)\)""")
    private val LEADING_THE_ARTICLE_REGEX =
        Regex("""^the\s+""", RegexOption.IGNORE_CASE)
    private val CARDINAL_ONLY_REST_REGEX = Regex(
        """^(?:N|S|E|W|NE|NW|SE|SW|North|South|East|West|Northeast|Northwest|Southeast|Southwest)$""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_ROUTE_NUMBER_SEGMENT_REGEX = Regex(
        """^(\d{1,4}[A-Za-z]?)(?:\s+(North|South|East|West|Northeast|Northwest|Southeast|Southwest|NE|NW|SE|SW|N|S|E|W))?$""",
        RegexOption.IGNORE_CASE
    )

    // Permanent Cuomo / MCB -> Tappan Zee Bridge rewrite patterns
    private val CUOMO_BRIDGE_REGEX = Regex(
        """\b(?:(?:Gov\.?|Governor)\s+)?(?:Mario\s+(?:M\.?\s+)?)?Cuomo\s+(?:Bridge\b|Brg\.(?!\w)|Brg\b|Br\.(?!\w)|Br\b|Crossing\b|Xing\.(?!\w)|Xing\b|Span\b)""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_MCB_REGEX = Regex("""\bMCB\b""", RegexOption.IGNORE_CASE)

    // Leaked parenthesized signage & Tri-State co-signed arterial rules (e.g., "(885) Tarrytown Rd" -> NY-119)
    private val TARRYTOWN_RD_REGEX = Regex(
        """\bTarrytown\s+(?:Road|Rd\.?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val PARENTHESIZED_885_REGEX = Regex("""\(\s*885\s*\)""")
    private val BARE_885_SEGMENT_REGEX = Regex("""^885$""")
    private val EXPLICIT_119_ROUTE_REGEX = Regex(
        """\b(?:NY[\s-]+119|New\s+York\s+(?:State\s+)?(?:Route\s+|Rte\.?\s+|Highway\s+|Hwy\.?\s+)?119|(?:State\s+)?(?:Route|Rte\.?|SR)[\s-]+119)\b""",
        RegexOption.IGNORE_CASE
    )
    private val LEAKED_PARENTHETICAL_NOISE_REGEX = Regex(
        """^(?:\#?(?:SH[\s-]+|REF[\s-]+)?\d{1,4}[A-Za-z]?|Exit\s+\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?|Ramp|Local(?:\s+Lanes?)?|Express(?:\s+Lanes?)?|Collector(?:\s+Lanes?)?|Distributor(?:\s+Lanes?)?|HOV(?:\s+Lanes?)?|Toll(?:\s+(?:Road|Rd\.?|Bridge|Br\.?|Lanes?))?|E-?ZPass|Cash|(?:North|South|East|West)(?:bound)?|NB|SB|EB|WB|N|S|E|W|(?:To|Toward|Towards)\s+.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val NAMED_CORRIDOR_WORD_REGEX = Regex(
        """\b(?:Thruway|Thwy|Expressway|Expy|Parkway|Pkwy|Turnpike|Tpke|Freeway|Fwy|Highway|Hwy|Tollway|Bridge|Brg|Tunnel|Tnl|Bypass|Byp|Boulevard|Blvd|Avenue|Ave|Street|St|Road|Rd|Drive|Dr)\b""",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_THE_CORRIDOR_SUFFIX_REGEX = Regex(
        """\b(?:Bridge|Brg\.?|Br\.?|Tunnel|Tnl\.?|Crossing|Xing\.?|Parkway|Pkwy\.?|Expressway|Expy\.?|Thruway|Thwy\.?|Turnpike|Tpke\.?|Freeway|Fwy\.?|Highway|Hwy\.?|Tollway)\b""",
        RegexOption.IGNORE_CASE
    )

    // Fork / maneuver verb & clipped "the right onto..." phrase sanitizers
    private val ROUNDABOUT_OR_EXIT_TARGET_REGEX = Regex(
        """^(?:at\s+the\s+roundabout[,\s]+take\s+the\s+\d+[A-Za-z]{0,2}\s+exit|(?:take\s+)?exit\s+\S+)\s+(?:onto|into|toward|towards|to|on|via)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val FORK_OR_MANEUVER_ONTO_TARGET_REGEX = Regex(
        """^(?:(?:keep|bear|stay|turn|merge|continue|proceed|head|go|drive|follow|enter|make|take)\b[^•|;]*?|(?:(?:on|to|in)\s+)?the\s+(?:slight\s+|sharp\s+)?(?:left|right|middle|center)\b[^•|;]*?|(?:slight|sharp)\s+(?:left|right)\b[^•|;]*?|(?:left|right)(?:\s+(?:lane|lanes|fork|ramp|side)|\s+at\s+the\s+fork)?)\s+\b(?:onto|into|via)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_LEADING_ONTO_TARGET_REGEX = Regex(
        """^(?:onto|into|via)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val FORK_OR_MANEUVER_TOWARD_TARGET_REGEX = Regex(
        """^(?:(?:keep|bear|stay|turn|merge|continue|proceed|head|go|drive|follow|enter|make|take)\b[^•|;]*?|(?:(?:on|to|in)\s+)?the\s+(?:slight\s+|sharp\s+)?(?:left|right|middle|center)\b[^•|;]*?|(?:slight|sharp)\s+(?:left|right)\b[^•|;]*?|(?:left|right)(?:\s+(?:lane|lanes|fork|ramp|side)|\s+at\s+the\s+fork)?)\s+\b(?:toward|towards)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_LEADING_TOWARD_TARGET_REGEX = Regex(
        """^(?:toward|towards)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val FORK_OR_MANEUVER_ON_TARGET_REGEX = Regex(
        """^(?:(?:keep|bear|stay|turn|merge|continue|proceed|head|go|drive|follow|enter|make|take)(?:\s+(?:(?:on|to|in)\s+)?(?:the\s+)?(?:slight\s+|sharp\s+)?(?:left|right|middle|center|straight|north|south|east|west|northeast|northwest|southeast|southwest))?(?:\s+(?:lane|lanes|fork|side))?(?:\s+at\s+the\s+fork)?|(?:(?:on|to|in)\s+)?the\s+(?:slight\s+|sharp\s+)?(?:left|right|middle|center)(?:\s+(?:lane|lanes|fork|side))?(?:\s+at\s+the\s+fork)?|(?:slight|sharp)\s+(?:left|right))\s+on\s+(?!(?:the\s+)?(?:left|right|middle|center|fork)\b)(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_TOWARD_CLAUSE_REGEX = Regex(
        """^(.+?)\s+\b(?:toward|towards)\b\s+.+$""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_NON_ROAD_TARGET_REGEX = Regex(
        """^(?:the\s+)?(?:ramp|slip\s+road|fork|roundabout|traffic\s+circle|highway|freeway|motorway|route|exit|ferry|(?:left|right|middle|center)(?:\s+(?:lane|lanes|fork|ramp|side))?|(?:your\s+)?destination)\b.*$""",
        RegexOption.IGNORE_CASE
    )
    private val CLIPPED_FORK_NO_VERB_PHRASE_REGEX = Regex(
        """^(?:(?:on|to|in)\s+)?the\s+(?:(slight|sharp)\s+)?(left|right|middle|center)(?:\s+(?:lane|lanes|fork|ramp|side))?(?:\s+at\s+the\s+fork)?(?:\s+(?:onto|into|on|toward|towards|to|via)(?:\s+(?:the\s+)?(?:ramp|slip\s+road|fork|highway|freeway|motorway|route|exit))?)?[.,:;]*$""",
        RegexOption.IGNORE_CASE
    )
    private val VERB_FORK_WITHOUT_ROAD_PHRASE_REGEX = Regex(
        """^(keep|bear|stay|turn|take|merge)\s+(?:(?:on|to|in)\s+)?(?:the\s+)?(?:(slight|sharp)\s+)?(left|right|middle|center|straight)(?:\s+(?:lane|lanes|fork|ramp|side))?(?:\s+at\s+the\s+fork)?(?:\s+(?:onto|into|on|toward|towards|to|via)(?:\s+(?:the\s+)?(?:ramp|slip\s+road|fork|highway|freeway|motorway|route|exit))?)?[.,:;]*$""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_MANEUVER_ACTION_PHRASE_REGEX = Regex(
        """^(?:(?:Keep|Bear|Stay|Turn|Merge)\s+(?:(?:Slight|Sharp)\s+)?(?:Left|Right|Straight)|(?:Slight|Sharp)\s+(?:Left|Right)|Continue|Merge)$""",
        RegexOption.IGNORE_CASE
    )

    // Leading / trailing house-number helpers
    private val LEADING_HOUSE_NUMBER_REGEX =
        Regex("""^(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)\s+(.+)$""")
    private val TRAILING_HOUSE_NUMBER_REGEX =
        Regex("""^(.+?)\s+(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)$""")

    private val TRAILING_CARDINAL_WORD_REGEX = Regex(
        """^(.*?)\s+(North|South|East|West|Northeast|Northwest|Southeast|Southwest|NE|NW|SE|SW|N|S|E|W)$""",
        RegexOption.IGNORE_CASE
    )

    private val OPTIONAL_TRAILING_DIR_GROUP =
        """(?:\s+(North|South|East|West|Northeast|Northwest|Southeast|Southwest|NE|NW|SE|SW|N|S|E|W))?"""

    private data class NamedAliasSpec(
        val badgeId: String,
        val kind: RouteBadgeKind,
        val jurisdictionCode: String?,
        val plainPrefix: String,
        val shieldLabel: String,
        val plainLabel: String,
        val pattern: Regex
    )

    // 13 Tri-State Crossings (Alias Dictionary First — matched BEFORE highway shields)
    private val CROSSING_ALIASES: List<NamedAliasSpec> = listOf(
        // 4 Tunnels ([TNL])
        NamedAliasSpec(
            badgeId = "CROSSING_TNL",
            kind = RouteBadgeKind.TUNNEL_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "TNL",
            shieldLabel = "QMT",
            plainLabel = "Queens-Midtown Tnl",
            pattern = Regex(
                """^(?:(?:Queens[\s-]+)?Midtown\s+(?:Tunnel|Tnl\.?)|QMT)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_TNL",
            kind = RouteBadgeKind.TUNNEL_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "TNL",
            shieldLabel = "LINCOLN TNL",
            plainLabel = "Lincoln Tnl",
            pattern = Regex(
                """^Lincoln\s+(?:Tunnel|Tnl\.?)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_TNL",
            kind = RouteBadgeKind.TUNNEL_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "TNL",
            shieldLabel = "BBT",
            plainLabel = "Brooklyn-Battery Tnl",
            pattern = Regex(
                """^(?:(?:Hugh\s+(?:L\.?\s+)?)?Carey\s+(?:Tunnel|Tnl\.?)|Brooklyn[\s-]+Battery\s+(?:Tunnel|Tnl\.?)|BBT)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_TNL",
            kind = RouteBadgeKind.TUNNEL_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "TNL",
            shieldLabel = "HOLLAND",
            plainLabel = "Holland Tnl",
            pattern = Regex(
                """^Holland\s+(?:Tunnel|Tnl\.?)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        // 9 Bridges ([BRG])
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "TZB",
            plainLabel = "Tappan Zee Bridge",
            pattern = Regex(
                """^(?:Tappan\s+Zee\s+(?:Bridge|Br\.?)|TZB)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "OUTERBRIDGE",
            plainLabel = "Outerbridge Crossing",
            pattern = Regex(
                """^Outerbridge(?:\s+(?:Crossing|Xing\.?|Bridge|Br\.?))?$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "MANHATTAN BR",
            plainLabel = "Manhattan Br",
            pattern = Regex(
                """^Manhattan\s+(?:Bridge|Br\.?)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "BROOKLYN BR",
            plainLabel = "Brooklyn Br",
            pattern = Regex(
                """^Brooklyn\s+(?:Bridge|Br\.?)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "WBURG BR",
            plainLabel = "Williamsburg Br",
            pattern = Regex(
                """^(?:Williamsburg|Wburg)\s+(?:Bridge|Br\.?)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "59TH ST BR",
            plainLabel = "59th St Br",
            pattern = Regex(
                """^(?:(?:Ed\s+Koch\s+)?Queensboro\s+(?:Bridge|Br\.?)|Ed\s+Koch\s+(?:Bridge|Br\.?)|59th\s+(?:Street|St\.?)\s+(?:Bridge|Br\.?))$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "GWB",
            plainLabel = "George Washington Br",
            pattern = Regex(
                """^(?:George\s+Washington\s+(?:Bridge|Br\.?)|GWB)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "RFK",
            plainLabel = "RFK Br",
            pattern = Regex(
                """^(?:(?:Robert\s+F\.?\s+Kennedy|RFK|Triborough|Triboro)\s+(?:Bridge|Br\.?)|RFK)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        ),
        NamedAliasSpec(
            badgeId = "CROSSING_BRG",
            kind = RouteBadgeKind.BRIDGE_CROSSING,
            jurisdictionCode = "NY",
            plainPrefix = "BRG",
            shieldLabel = "VNB",
            plainLabel = "Verrazzano-Narrows Br",
            pattern = Regex(
                """^(?:Verrazz?ano(?:[\s-]+Narrows)?\s+(?:Bridge|Br\.?)|VNB)$OPTIONAL_TRAILING_DIR_GROUP$""",
                RegexOption.IGNORE_CASE
            )
        )
    )

    // Selective Regional US Parkway & Toll Road Packs (Tri-State + CA / TX / FL / PNW / Midwest / Mountain West)
    private val REGIONAL_PARKWAY_AND_TOLL_ALIASES: List<NamedAliasSpec> = listOf(
        // Tri-State Parkways & Toll Roads
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "NSP",
            plainLabel = "Northern State Pkwy",
            pattern = Regex("""^(?:Northern\s+State\s+(?:Parkway|Pkwy\.?)|NSP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "BRP",
            plainLabel = "Bronx River Pkwy",
            pattern = Regex("""^(?:Bronx\s+River\s+(?:Parkway|Pkwy\.?)|BRP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "SSP",
            plainLabel = "Southern State Pkwy",
            pattern = Regex("""^(?:Southern\s+State\s+(?:Parkway|Pkwy\.?)|SSP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "SMP",
            plainLabel = "Saw Mill River Pkwy",
            pattern = Regex("""^(?:Saw\s+Mill(?:\s+River)?\s+(?:Parkway|Pkwy\.?)|SMP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "HUTCH",
            plainLabel = "Hutchinson River Pkwy",
            pattern = Regex("""^(?:Hutchinson\s+River\s+(?:Parkway|Pkwy\.?)|HUTCH)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "SBP",
            plainLabel = "Sprain Brook Pkwy",
            pattern = Regex("""^(?:Sprain\s+Brook\s+(?:Parkway|Pkwy\.?)|SBP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NY",
            plainPrefix = "PKWY",
            shieldLabel = "CCP",
            plainLabel = "Cross County Pkwy",
            pattern = Regex("""^(?:Cross\s+County\s+(?:Parkway|Pkwy\.?)|CCP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "CT",
            plainPrefix = "PKWY",
            shieldLabel = "MERRITT",
            plainLabel = "Merritt Pkwy",
            pattern = Regex("""^(?:Merritt\s+(?:Parkway|Pkwy\.?)|MERRITT)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "CT",
            plainPrefix = "PKWY",
            shieldLabel = "WCP",
            plainLabel = "Wilbur Cross Pkwy",
            pattern = Regex("""^(?:Wilbur\s+Cross\s+(?:Parkway|Pkwy\.?)|WCP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "NJ",
            plainPrefix = "PKWY",
            shieldLabel = "GSP",
            plainLabel = "Garden State Pkwy",
            pattern = Regex("""^(?:Garden\s+State\s+(?:Parkway|Pkwy\.?)|GSP)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "NJ",
            plainPrefix = "TPKE",
            shieldLabel = "NJTPK",
            plainLabel = "New Jersey Tpke",
            pattern = Regex("""^(?:(?:New\s+Jersey|NJ)\s+(?:Turnpike|Tpke\.?)|NJTPK)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "PA",
            plainPrefix = "TPKE",
            shieldLabel = "PATPK",
            plainLabel = "Pennsylvania Tpke",
            pattern = Regex("""^(?:(?:Pennsylvania|PA)\s+(?:Turnpike|Tpke\.?)|PATPK)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "MA",
            plainPrefix = "TPKE",
            shieldLabel = "MASS PIKE",
            plainLabel = "Massachusetts Tpke",
            pattern = Regex("""^(?:Massachusetts\s+(?:Turnpike|Tpke\.?)|Mass\s+Pike)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        // California (CA)
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "CA",
            plainPrefix = "PKWY",
            shieldLabel = "PCH",
            plainLabel = "Pacific Coast Hwy",
            pattern = Regex("""^(?:Pacific\s+Coast\s+(?:Highway|Hwy\.?)|PCH)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "CA",
            plainPrefix = "TOLL",
            shieldLabel = "FOOTHILL TOLL",
            plainLabel = "Foothill Toll Rd",
            pattern = Regex("""^Foothill\s+Toll\s+(?:Road|Rd\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        // Texas (TX)
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "TX",
            plainPrefix = "TOLL",
            shieldLabel = "DNT",
            plainLabel = "Dallas North Tollway",
            pattern = Regex("""^(?:Dallas\s+North\s+Tollway|DNT)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "TX",
            plainPrefix = "TOLL",
            shieldLabel = "PGBT",
            plainLabel = "President George Bush Tpke",
            pattern = Regex("""^(?:(?:President\s+)?George\s+Bush\s+(?:Turnpike|Tpke\.?)|PGBT)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "TX",
            plainPrefix = "TOLL",
            shieldLabel = "SAM HOUSTON",
            plainLabel = "Sam Houston Tollway",
            pattern = Regex("""^Sam\s+Houston\s+Tollway$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "TX",
            plainPrefix = "TOLL",
            shieldLabel = "HARDY TOLL",
            plainLabel = "Hardy Toll Rd",
            pattern = Regex("""^Hardy\s+Toll\s+(?:Road|Rd\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        // Florida (FL)
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "FL",
            plainPrefix = "TPKE",
            shieldLabel = "FL TPK",
            plainLabel = "Florida's Tpke",
            pattern = Regex("""^(?:Florida'?s?\s+(?:Turnpike|Tpke\.?)|FL\s+TPK)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "FL",
            plainPrefix = "TOLL",
            shieldLabel = "SAWGRASS",
            plainLabel = "Sawgrass Expy",
            pattern = Regex("""^Sawgrass\s+(?:Expressway|Expy\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "FL",
            plainPrefix = "TOLL",
            shieldLabel = "SUNCOAST",
            plainLabel = "Suncoast Pkwy",
            pattern = Regex("""^Suncoast\s+(?:Parkway|Pkwy\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        // Pacific Northwest (PNW)
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "OR",
            plainPrefix = "PKWY",
            shieldLabel = "SUNSET HWY",
            plainLabel = "Sunset Hwy",
            pattern = Regex("""^Sunset\s+(?:Highway|Hwy\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        // Midwest (IL / OH / IN / KS / OK)
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "OH",
            plainPrefix = "TPKE",
            shieldLabel = "OH TPK",
            plainLabel = "Ohio Tpke",
            pattern = Regex("""^(?:Ohio\s+(?:Turnpike|Tpke\.?)|OH\s+TPK)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "IN",
            plainPrefix = "TOLL",
            shieldLabel = "IN TOLL",
            plainLabel = "Indiana Toll Rd",
            pattern = Regex("""^Indiana\s+Toll\s+(?:Road|Rd\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "IL",
            plainPrefix = "TOLL",
            shieldLabel = "SKYWAY",
            plainLabel = "Chicago Skyway",
            pattern = Regex("""^Chicago\s+Skyway$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "IL",
            plainPrefix = "TOLL",
            shieldLabel = "TRI-STATE TOLL",
            plainLabel = "Tri-State Tollway",
            pattern = Regex("""^Tri[\s-]+State\s+Tollway$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "KS",
            plainPrefix = "TPKE",
            shieldLabel = "KS TPK",
            plainLabel = "Kansas Tpke",
            pattern = Regex("""^(?:Kansas\s+(?:Turnpike|Tpke\.?)|KS\s+TPK)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "IL",
            plainPrefix = "PKWY",
            shieldLabel = "LAKE SHORE DR",
            plainLabel = "Lake Shore Dr",
            pattern = Regex("""^(?:DuSable\s+)?Lake\s+Shore\s+(?:Drive|Dr\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        // Mountain West (CO / UT / AZ / NV)
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "CO",
            plainPrefix = "TOLL",
            shieldLabel = "E-470",
            plainLabel = "E-470",
            pattern = Regex("""^E[\s-]?470$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "TOLL_ROAD",
            kind = RouteBadgeKind.TOLL_ROAD,
            jurisdictionCode = "CO",
            plainPrefix = "TOLL",
            shieldLabel = "NW PKWY",
            plainLabel = "Northwest Pkwy",
            pattern = Regex("""^Northwest\s+(?:Parkway|Pkwy\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        ),
        NamedAliasSpec(
            badgeId = "PARKWAY_ALIAS",
            kind = RouteBadgeKind.PARKWAY_ALIAS,
            jurisdictionCode = "UT",
            plainPrefix = "PKWY",
            shieldLabel = "LEGACY PKWY",
            plainLabel = "Legacy Pkwy",
            pattern = Regex("""^Legacy\s+(?:Parkway|Pkwy\.?)$OPTIONAL_TRAILING_DIR_GROUP$""", RegexOption.IGNORE_CASE)
        )
    )

    // US & Canada Highway Shield Regexes
    private val INTERSTATE_REGEX = Regex(
        """^(?:I[\s-]+|Interstate(?:\s+(?:Highway|Hwy\.?|Route|Rte\.?))?\s+)(\d{1,3}(?:[A-Za-z])?)(?:\s+([A-Za-z]))?$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val US_HIGHWAY_REGEX = Regex(
        """^(?:(?:U\.?S\.?|United\s+States)(?:[\s-]+|\s+(?:Highway|Hwy\.?|Route|Rte\.?)\s+))(\d{1,3}(?:[A-Za-z])?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val COUNTY_ROUTE_REGEX = Regex(
        """^(?:(?:(AL|AK|AZ|AR|CA|CO|CT|DE|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VT|VA|WA|WV|WI|WY)[\s-]+)?(?:C[RH][\s-]+|County\s+(?:Highway|Hwy\.?|Route|Rte\.?|Road|Rd\.?)\s+)|Clark\s+County\s+|CC[\s-]+)(\d{1,4}[A-Za-z]?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val US_STATE_CODES_GROUP =
        "AL|AK|AZ|AR|CA|CO|CT|DE|DC|FL|GA|HI|ID|IL|IN|IA|KS|KY|LA|ME|MD|MA|MI|MN|MS|MO|MT|NE|NV|NH|NJ|NM|NY|NC|ND|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VT|VA|WA|WV|WI|WY"

    private val FULL_US_STATE_TO_CODE: Map<String, String> = mapOf(
        "alabama" to "AL", "alaska" to "AK", "arizona" to "AZ", "arkansas" to "AR",
        "california" to "CA", "colorado" to "CO", "connecticut" to "CT", "delaware" to "DE",
        "district of columbia" to "DC", "florida" to "FL", "georgia" to "GA", "hawaii" to "HI",
        "idaho" to "ID", "illinois" to "IL", "indiana" to "IN", "iowa" to "IA",
        "kansas" to "KS", "kentucky" to "KY", "louisiana" to "LA", "maine" to "ME",
        "maryland" to "MD", "massachusetts" to "MA", "michigan" to "MI", "minnesota" to "MN",
        "mississippi" to "MS", "missouri" to "MO", "montana" to "MT", "nebraska" to "NE",
        "nevada" to "NV", "new hampshire" to "NH", "new jersey" to "NJ", "new mexico" to "NM",
        "new york" to "NY", "north carolina" to "NC", "north dakota" to "ND", "ohio" to "OH",
        "oklahoma" to "OK", "oregon" to "OR", "pennsylvania" to "PA", "rhode island" to "RI",
        "south carolina" to "SC", "south dakota" to "SD", "tennessee" to "TN", "texas" to "TX",
        "utah" to "UT", "vermont" to "VT", "virginia" to "VA", "washington" to "WA",
        "west virginia" to "WV", "wisconsin" to "WI", "wyoming" to "WY"
    )

    private val FULL_US_STATE_ROUTE_REGEX = Regex(
        """^(${
            FULL_US_STATE_TO_CODE.keys
                .sortedByDescending { it.length }
                .joinToString("|") { it.split(' ').joinToString("""\s+""") }
        })(?:\s+(?:State\s+)?(?:Route|Rte\.?|Highway|Hwy\.?|Road|Rd\.?))?\s+(\d{1,4}[A-Za-z]?)(?:\s+([A-Za-z]))?$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val CODE_US_STATE_ROUTE_REGEX = Regex(
        """^($US_STATE_CODES_GROUP)(?:[\s-]+|\s+(?:State\s+)?(?:Route|Rte\.?|Highway|Hwy\.?|Road|Rd\.?)\s+)(\d{1,4}[A-Za-z]?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_STATE_ROUTE_REGEX = Regex(
        """^(?:SR[\s-]+|State\s+(?:Road|Rd\.?|Route|Rte\.?|Highway|Hwy\.?)\s+|(?:Route|Rte\.?)\s+|(?:FM|RM|Farm\s+to\s+Market(?:\s+Road)?|Ranch\s+to\s+Market(?:\s+Road)?)\s+|Loop\s+)(\d{1,4}[A-Za-z]?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    // Canada Trans-Canada & Provincial Routes
    private val CANADA_TRANS_CANADA_REGEX = Regex(
        """^(?:Trans[\s-]+Canada(?:\s+(?:Highway|Hwy\.?|Route|Rte\.?))?|TCH)(?:[\s-]+(\d{1,3}[A-Za-z]?))?$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val CANADA_PROVINCE_NAME_TO_CODE: Map<String, String> = mapOf(
        "ontario" to "ON",
        "king's" to "ON",
        "kings" to "ON",
        "quebec" to "QC",
        "québec" to "QC",
        "british columbia" to "BC",
        "alberta" to "AB",
        "manitoba" to "MB",
        "saskatchewan" to "SK",
        "nova scotia" to "NS",
        "new brunswick" to "NB",
        "newfoundland and labrador" to "NL",
        "newfoundland" to "NL",
        "prince edward island" to "PE",
        "pei" to "PE"
    )

    private val CANADA_PROVINCE_CODES_GROUP = "ON|QC|BC|AB|MB|SK|NS|NB|NL|PE"

    private val CANADA_FULL_PROVINCIAL_REGEX = Regex(
        """^(${
            CANADA_PROVINCE_NAME_TO_CODE.keys
                .sortedByDescending { it.length }
                .joinToString("|") { it.split(' ').joinToString("""\s+""") }
        })(?:\s+(?:Provincial\s+)?(?:Highway|Hwy\.?|Route|Rte\.?|Autoroute))?\s+(\d{1,4}[A-Za-z]?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val CANADA_CODE_PROVINCIAL_REGEX = Regex(
        """^($CANADA_PROVINCE_CODES_GROUP)(?:[\s-]+|\s+(?:Highway|Hwy\.?|Route|Rte\.?|Autoroute)\s+)(\d{1,4}[A-Za-z]?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    private val QUEBEC_AUTOROUTE_REGEX = Regex(
        """^(?:Autoroute\s+|A[\s-]+)(\d{1,3}[A-Za-z]?)$OPTIONAL_TRAILING_DIR_GROUP$""",
        RegexOption.IGNORE_CASE
    )

    // Whole-word deterministic abbreviations for street & expressway text
    private val ABBREV_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\bCounty\s+(?:Highway|Hwy\.?|Route|Rte\.?|Road|Rd\.?)\b""", RegexOption.IGNORE_CASE) to "CH",
        Regex("""\bState\s+(?:Road|Rd\.?|Route|Rte\.?|Highway|Hwy\.?)\b""", RegexOption.IGNORE_CASE) to "SR",
        Regex("""\bInterstate(?:\s+(?:Highway|Hwy\.?|Route|Rte\.?))?\s+(\d{1,3}[A-Za-z]?)\b""", RegexOption.IGNORE_CASE) to "I-$1",
        Regex("""\b(?:U\.?S\.?|United\s+States)\s+(?:Highway|Hwy\.?|Route|Rte\.?)\s+(\d{1,3}[A-Za-z]?)\b""", RegexOption.IGNORE_CASE) to "US-$1",
        Regex("""\bParkway\b""", RegexOption.IGNORE_CASE) to "Pkwy",
        Regex("""\bTurnpike\b""", RegexOption.IGNORE_CASE) to "Tpke",
        Regex("""\bExpressway\b""", RegexOption.IGNORE_CASE) to "Expy",
        Regex("""\bFreeway\b""", RegexOption.IGNORE_CASE) to "Fwy",
        Regex("""\bThruway\b""", RegexOption.IGNORE_CASE) to "Thwy",
        Regex("""\bBypass\b""", RegexOption.IGNORE_CASE) to "Byp",
        Regex("""\bTransverse\b""", RegexOption.IGNORE_CASE) to "Transv",
        Regex("""\bAvenue\b""", RegexOption.IGNORE_CASE) to "Ave",
        Regex("""\bStreet\b""", RegexOption.IGNORE_CASE) to "St",
        Regex("""\bRoad\b""", RegexOption.IGNORE_CASE) to "Rd",
        Regex("""\bBoulevard\b""", RegexOption.IGNORE_CASE) to "Blvd",
        Regex("""\bDrive\b""", RegexOption.IGNORE_CASE) to "Dr",
        Regex("""\bLane\b""", RegexOption.IGNORE_CASE) to "Ln",
        Regex("""\bCourt\b""", RegexOption.IGNORE_CASE) to "Ct",
        Regex("""\bPlace\b""", RegexOption.IGNORE_CASE) to "Pl",
        Regex("""\bCircle\b""", RegexOption.IGNORE_CASE) to "Cir",
        Regex("""\bTerrace\b""", RegexOption.IGNORE_CASE) to "Ter",
        Regex("""\bTrail\b""", RegexOption.IGNORE_CASE) to "Trl",
        Regex("""\bAlley\b""", RegexOption.IGNORE_CASE) to "Aly"
    )

    private val STREET_SUFFIX_SET: Set<String> = setOf(
        "ave", "st", "rd", "blvd", "dr", "ln", "ct", "pl", "cir", "ter", "trl", "aly",
        "pkwy", "tpke", "expy", "fwy", "thwy", "byp", "hwy", "way", "loop", "plaza", "sq"
    )

    private val CARDINAL_WORD_MAP: Map<String, String> = mapOf(
        "north" to "N",
        "south" to "S",
        "east" to "E",
        "west" to "W",
        "northeast" to "NE",
        "northwest" to "NW",
        "southeast" to "SE",
        "southwest" to "SW",
        "n" to "N",
        "s" to "S",
        "e" to "E",
        "w" to "W",
        "ne" to "NE",
        "nw" to "NW",
        "se" to "SE",
        "sw" to "SW"
    )

    private enum class SegmentTier {
        CROSSING,
        INTERSTATE,
        US_HIGHWAY,
        NON_INTERSTATE_ROUTE,
        COMMON_STREET
    }

    private val EMBEDDED_LEADING_ROUTE_TOKEN_REGEX = Regex(
        """^((?:(?:I|US|C[RH]|CC|SR|FM|RM|(?:$US_STATE_CODES_GROUP)|(?:$CANADA_PROVINCE_CODES_GROUP))-\d{1,4}[A-Za-z]?|(?:C[RH]|CC|SR|Route|Rte\.?)\s+\d{1,4}[A-Za-z]?|(?:County|State)\s+(?:Highway|Hwy\.?|Route|Rte\.?|Road|Rd\.?)\s+\d{1,4}[A-Za-z]?)(?:\s+(?:North|South|East|West|NE|NW|SE|SW|N|S|E|W))?)\s+([A-Za-z].+)$""",
        RegexOption.IGNORE_CASE
    )

    private val EMBEDDED_TRAILING_ROUTE_TOKEN_REGEX = Regex(
        """^([A-Za-z].+?)\s+((?:(?:I|US|C[RH]|CC|SR|FM|RM|(?:$US_STATE_CODES_GROUP)|(?:$CANADA_PROVINCE_CODES_GROUP))-\d{1,4}[A-Za-z]?|(?:C[RH]|CC|SR|Route|Rte\.?)\s+\d{1,4}[A-Za-z]?|(?:County|State)\s+(?:Highway|Hwy\.?|Route|Rte\.?|Road|Rd\.?)\s+\d{1,4}[A-Za-z]?)(?:\s+(?:North|South|East|West|NE|NW|SE|SW|N|S|E|W))?)$""",
        RegexOption.IGNORE_CASE
    )

    private val NON_STREET_ROUTE_MODIFIER_SET: Set<String> = setOf(
        "hwy", "highway", "rd", "road", "rte", "route", "ext", "extension",
        "spur", "byp", "bypass", "bus", "business", "alt", "alternate", "truck"
    )

    /**
     * Pure-JVM predicate returning `true` ONLY for Interstate route badges (`I-287 E`) that
     * render shield-first ahead of local expressways/streets, and `false` for all non-Interstate
     * routes (`US-1 N`, `NY-119`, `CH-153`, etc.) which order street-name-first when paired with
     * a named street (`Boston Post Rd • [US-1 N]`).
     */
    fun isShieldFirstBadgeKind(kind: RouteBadgeKind): Boolean = when (kind) {
        RouteBadgeKind.INTERSTATE -> true
        RouteBadgeKind.US_HIGHWAY,
        RouteBadgeKind.STATE_ROUTE,
        RouteBadgeKind.COUNTY_ROUTE,
        RouteBadgeKind.PARKWAY_ALIAS,
        RouteBadgeKind.TOLL_ROAD,
        RouteBadgeKind.CANADA_PROVINCIAL,
        RouteBadgeKind.CANADA_TRANS_CANADA,
        RouteBadgeKind.TUNNEL_CROSSING,
        RouteBadgeKind.BRIDGE_CROSSING -> false
    }

    /**
     * Pure-JVM helper extracting the specific target road or route token from a fork or turn
     * instruction (including malformed/clipped phrases like `"Keep the right onto I-287 E"`,
     * `"Keep on the right onto (885) Tarrytown Rd"`, or `"the right onto NY-119"`), returning
     * `""` when no specific target road follows (e.g., `"Keep the right"`, `"the right onto"`,
     * `"Keep right at the fork"`, `"Keep right onto the ramp"`).
     */
    fun extractForkOrManeuverTargetRoad(raw: String?): String {
        val withoutDest = AddressDisplayFormatter.stripTrailingDestinationClause(raw?.trim().orEmpty())
        val cleaned = normalizeWhitespace(withoutDest).trimEnd('.', ',', ';', ':')
        if (cleaned.isEmpty() || AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleaned)) {
            return ""
        }

        var usedOntoPreposition = false
        val rawCandidate = ROUNDABOUT_OR_EXIT_TARGET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)
            ?: FORK_OR_MANEUVER_ONTO_TARGET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)?.also {
                usedOntoPreposition = true
            }
            ?: BARE_LEADING_ONTO_TARGET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)?.also {
                usedOntoPreposition = true
            }
            ?: FORK_OR_MANEUVER_TOWARD_TARGET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)
            ?: BARE_LEADING_TOWARD_TARGET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)
            ?: FORK_OR_MANEUVER_ON_TARGET_REGEX.matchEntire(cleaned)?.groupValues?.getOrNull(1)
            ?: return ""

        var candidate = normalizeWhitespace(rawCandidate).trimEnd('.', ',', ';', ':')
        if (usedOntoPreposition) {
            TRAILING_TOWARD_CLAUSE_REGEX.matchEntire(candidate)?.let { m ->
                val beforeToward = normalizeWhitespace(m.groupValues[1]).trimEnd('.', ',', ';', ':')
                if (beforeToward.isNotEmpty() && !GENERIC_NON_ROAD_TARGET_REGEX.matches(beforeToward)) {
                    candidate = beforeToward
                }
            }
        }
        candidate = AddressDisplayFormatter.stripDanglingManeuverPreposition(candidate)
        if (candidate.isEmpty() || GENERIC_NON_ROAD_TARGET_REGEX.matches(candidate)) {
            return ""
        }
        val tzbRewritten = normalizeWhitespace(rewriteTappanZeeAliases(candidate))
        val articleCleaned = stripLeadingTheBeforeCorridor(tzbRewritten)
        return cleanLeakedParenthesizedSignageAndCoSignedRoutes(articleCleaned)
            .ifBlank { articleCleaned }
    }

    /**
     * Pure-JVM fork/maneuver phrase sanitizer ensuring phrases such as
     * `"Keep the right onto I-287 E"`, `"Keep on the right onto (885) Tarrytown Rd"`, or
     * pre-clipped `"the right onto..."` either strip cleanly to their target road/route token
     * or render a properly capitalized maneuver phrase (`"Keep Right"`, `"Keep Left"`, etc.)
     * instead of leaking lowercase `"the right onto"`.
     */
    fun sanitizeForkAndManeuverPhrase(raw: String?): String {
        val trimmed = normalizeWhitespace(raw)
        if (trimmed.isEmpty()) return ""
        if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) return trimmed

        val extractedTarget = extractForkOrManeuverTargetRoad(trimmed)
        if (extractedTarget.isNotEmpty()) {
            return extractedTarget
        }

        val withoutDest = normalizeWhitespace(
            AddressDisplayFormatter.stripTrailingDestinationClause(trimmed)
        ).trimEnd('.', ',', ';', ':')

        CLIPPED_FORK_NO_VERB_PHRASE_REGEX.matchEntire(withoutDest)?.let { m ->
            val modifier = m.groupValues[1].trim()
            val side = formatCapitalizedForkSide(m.groupValues[2])
            return if (modifier.isNotEmpty()) {
                "${capitalizeWordAscii(modifier)} $side"
            } else {
                "Keep $side"
            }
        }

        VERB_FORK_WITHOUT_ROAD_PHRASE_REGEX.matchEntire(withoutDest)?.let { m ->
            val rawVerb = m.groupValues[1].lowercase(Locale.US)
            val modifier = m.groupValues[2].trim()
            val side = formatCapitalizedForkSide(m.groupValues[3])
            val canonicalVerb = when (rawVerb) {
                "take", "stay", "keep" -> "Keep"
                "bear" -> "Bear"
                "turn" -> "Turn"
                "merge" -> "Merge"
                else -> capitalizeWordAscii(rawVerb)
            }
            return if (modifier.isNotEmpty() && canonicalVerb == "Turn") {
                "${capitalizeWordAscii(modifier)} $side"
            } else {
                "$canonicalVerb $side"
            }
        }

        return stripLeadingTheBeforeCorridor(rewriteTappanZeeAliases(trimmed))
    }

    /**
     * Pure-JVM cleaner for leaked parenthesized GIS/signage codes and Tri-State co-signed state
     * routes (e.g., `"(885) Tarrytown Rd"` -> `"Tarrytown Rd • NY-119"`, unwrapping parenthesized
     * shields like `"(NY-119) Tarrytown Rd"`, dropping leaked codes like `"(987D)"`, and
     * permanently rewriting Mario Cuomo Bridge / `MCB` variants to `"Tappan Zee Bridge"`).
     */
    fun cleanLeakedParenthesizedSignageAndCoSignedRoutes(raw: String?): String {
        val trimmed = normalizeWhitespace(raw)
        if (trimmed.isEmpty()) return ""
        if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) return trimmed

        var working = normalizeWhitespace(rewriteTappanZeeAliases(trimmed))
        val hasTarrytownRd = TARRYTOWN_RD_REGEX.containsMatchIn(working)
        val hadParen885 = PARENTHESIZED_885_REGEX.containsMatchIn(working)
        val initialPartsFor885Check = working.split(SEGMENT_SPLIT_REGEX).map { normalizeWhitespace(it) }
        val hadBare885Segment = hasTarrytownRd && initialPartsFor885Check.any { BARE_885_SEGMENT_REGEX.matches(it) }

        if (hasTarrytownRd && (hadParen885 || hadBare885Segment)) {
            working = normalizeWhitespace(PARENTHESIZED_885_REGEX.replace(working, " "))
            val cleanedParts = working.split(SEGMENT_SPLIT_REGEX)
                .map { normalizeWhitespace(it) }
                .filter { it.isNotEmpty() && !BARE_885_SEGMENT_REGEX.matches(it) }
                .toMutableList()
            val joinedCheck = cleanedParts.joinToString(" • ")
            if (!EXPLICIT_119_ROUTE_REGEX.containsMatchIn(joinedCheck)) {
                cleanedParts.add("NY-119")
            }
            working = cleanedParts.joinToString(" • ")
        }

        if (!working.contains('(')) {
            return normalizeWhitespace(working)
        }

        val topSegments = working.split(SEGMENT_SPLIT_REGEX)
            .map { normalizeWhitespace(it) }
            .filter { it.isNotEmpty() }
        if (topSegments.isEmpty()) return ""

        val cleanedSegments = ArrayList<String>(topSegments.size * 2)
        for (seg in topSegments) {
            if (!seg.contains('(') || !seg.contains(')')) {
                cleanedSegments.add(seg)
                continue
            }
            val inners = INLINE_PARENTHETICAL_REGEX.findAll(seg)
                .map { normalizeWhitespace(rewriteTappanZeeAliases(it.groupValues[1])) }
                .filter { it.isNotEmpty() }
                .toList()
            val outer = normalizeWhitespace(INLINE_PARENTHETICAL_REGEX.replace(seg, " "))
                .trim(' ', ',', ';', ':', '-', '–', '—', '•', '/')
                .let { normalizeWhitespace(it) }
            if (outer.isNotEmpty()) {
                cleanedSegments.add(outer)
            }
            for (inner in inners) {
                val innerSubs = splitCommaAwareRouteCandidates(inner)
                for (sub in innerSubs) {
                    val cleanSub = stripLeadingTheBeforeCorridor(normalizeWhitespace(sub))
                    if (cleanSub.isEmpty()) continue
                    when {
                        parseNonStreetRouteOrAliasSegment(cleanSub) != null ->
                            cleanedSegments.add(cleanSub)
                        !LEAKED_PARENTHETICAL_NOISE_REGEX.matches(cleanSub) &&
                            NAMED_CORRIDOR_WORD_REGEX.containsMatchIn(cleanSub) ->
                            cleanedSegments.add(cleanSub)
                    }
                }
            }
        }
        return cleanedSegments.joinToString(" • ").let { normalizeWhitespace(it) }
    }

    private fun stripLeadingTheBeforeCorridor(text: String): String {
        val cleaned = normalizeWhitespace(text)
        if (!LEADING_THE_ARTICLE_REGEX.containsMatchIn(cleaned)) return cleaned
        val withoutThe = normalizeWhitespace(LEADING_THE_ARTICLE_REGEX.replace(cleaned, ""))
        if (withoutThe.isEmpty()) return cleaned
        return if (
            parseNonStreetRouteOrAliasSegment(withoutThe) != null ||
            LEADING_THE_CORRIDOR_SUFFIX_REGEX.containsMatchIn(withoutThe)
        ) {
            withoutThe
        } else {
            cleaned
        }
    }

    private fun formatCapitalizedForkSide(rawSide: String): String =
        when (rawSide.trim().lowercase(Locale.US)) {
            "left" -> "Left"
            "right" -> "Right"
            "middle", "center", "straight" -> "Straight"
            else -> capitalizeWordAscii(rawSide.trim())
        }

    private fun capitalizeWordAscii(word: String): String {
        if (word.isEmpty()) return ""
        val lower = word.lowercase(Locale.US)
        return lower.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
    }

    private fun isStandaloneManeuverActionPhrase(segment: String): Boolean =
        STANDALONE_MANEUVER_ACTION_PHRASE_REGEX.matches(normalizeWhitespace(segment))

    private fun splitCommaAwareRouteCandidates(segment: String): List<String> {
        val parts = segment.split(SEGMENT_SPLIT_REGEX)
            .map { normalizeWhitespace(it) }
            .filter { it.isNotEmpty() }
        val out = ArrayList<String>(parts.size * 2)
        for (part in parts) {
            if (!part.contains(',')) {
                out.add(part)
                continue
            }
            val commaTokens = part.split(',')
                .map { normalizeWhitespace(it) }
                .filter { it.isNotEmpty() }
            if (commaTokens.size >= 2 && parseNonStreetRouteOrAliasSegment(commaTokens.first()) != null) {
                out.addAll(commaTokens)
            } else if (
                commaTokens.size == 2 &&
                parseNonStreetRouteOrAliasSegment(commaTokens[1]) != null &&
                !CARDINAL_ONLY_REST_REGEX.matches(commaTokens[1])
            ) {
                out.addAll(commaTokens)
            } else {
                out.add(part)
            }
        }
        return out
    }

    /**
     * Pure-JVM helper returning `true` when [raw] contains at least one named common-street or
     * named-expressway segment (as opposed to being blank or purely route-shield/route-number tokens
     * such as `"NY-119"`, `"119"`, or `"CH-153"`).
     */
    fun hasNamedStreetSegment(raw: String?, preserveHouseNumber: Boolean = false): Boolean {
        val trimmed = normalizeWhitespace(raw)
        if (trimmed.isEmpty() || AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) {
            return false
        }
        val stateStripped = AddressDisplayFormatter.stripLeadingBareStatePrefix(trimmed)
        if (stateStripped.isEmpty() || AddressDisplayFormatter.isUncommittedPlaceholderStreet(stateStripped)) {
            return false
        }
        val forkCleaned = sanitizeForkAndManeuverPhrase(stateStripped)
        if (forkCleaned.isEmpty() || isStandaloneManeuverActionPhrase(forkCleaned)) {
            return false
        }
        val signageCleaned = cleanLeakedParenthesizedSignageAndCoSignedRoutes(forkCleaned)
        val segments = expandCompoundSegments(signageCleaned)
        return segments.any { seg ->
            if (BARE_ROUTE_NUMBER_SEGMENT_REGEX.matches(seg) || isStandaloneManeuverActionPhrase(seg)) {
                false
            } else {
                parseSegment(seg, preserveHouseNumber)?.tier == SegmentTier.COMMON_STREET
            }
        }
    }

    private data class ParsedSegment(
        val tier: SegmentTier,
        val badge: RouteBadgeToken?,
        val shieldSuffix: String,
        val plainDisplay: String,
        val dedupeKey: String
    )

    private fun normalizeWhitespace(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(WHITESPACE_REGEX, " ")
    }

    private fun abbreviateDirection(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return CARDINAL_WORD_MAP[raw.trim().lowercase(Locale.US)]
    }

    /**
     * Permanently rewrites any case-insensitive variant of Governor Mario M. Cuomo Bridge,
     * Mario M. Cuomo Bridge, Mario Cuomo Bridge, Cuomo Bridge, or standalone `MCB` to
     * `"Tappan Zee Bridge"`.
     */
    fun rewriteTappanZeeAliases(raw: String): String {
        if (raw.isBlank()) return raw
        var updated = CUOMO_BRIDGE_REGEX.replace(raw, "Tappan Zee Bridge")
        updated = STANDALONE_MCB_REGEX.replace(updated, "Tappan Zee Bridge")
        return updated
    }

    /**
     * Formats [raw] into structured road tokens and plain-text fallback.
     *
     * Rules enforced:
     * 1. Blank or `"Unknown"` placeholder returns unchanged with zero badges.
     * 2. Permanent Cuomo/MCB -> `Tappan Zee Bridge` rewrite + bare state-prefix strip first.
     * 3. Alias Dictionary First — 13 Tri-State crossings (`[TNL]` / `[BRG]`) matched before shields.
     * 4. Two-Tier Ordering (`BUG-05`):
     *    - Interstates (`I-*`) ALWAYS first, followed by ` • <Local Expressway>` with redundant
     *      trailing cardinal matching the Interstate direction stripped.
     *    - Non-Interstate numbered routes (County / State / US / Canada / Parkways / Toll) place
     *      common street name FIRST, followed by ` • [shield] N` (or ` • CH N`).
     * 5. Total concurrent badges capped at [maxBadges] (default [MAX_CONCURRENT_SHIELDS] = 2).
     */
    fun formatRoad(
        raw: String?,
        supportsRouteShields: Boolean,
        preserveHouseNumber: Boolean = false,
        maxBadges: Int = MAX_CONCURRENT_SHIELDS
    ): FormattedRoadDisplay {
        val trimmed = normalizeWhitespace(raw)
        if (trimmed.isEmpty()) {
            return FormattedRoadDisplay(
                plainText = "",
                tokens = emptyList(),
                badges = emptyList()
            )
        }

        // Build 110 Guardrail: never strip/mangle "Unknown" placeholder
        if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) {
            return FormattedRoadDisplay(
                plainText = trimmed,
                tokens = listOf(RoadRenderToken.Text(trimmed)),
                badges = emptyList()
            )
        }

        val stateStripped = AddressDisplayFormatter.stripLeadingBareStatePrefix(trimmed)
        if (stateStripped.isEmpty()) {
            return FormattedRoadDisplay(
                plainText = "",
                tokens = emptyList(),
                badges = emptyList()
            )
        }
        if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(stateStripped)) {
            return FormattedRoadDisplay(
                plainText = stateStripped,
                tokens = listOf(RoadRenderToken.Text(stateStripped)),
                badges = emptyList()
            )
        }

        val forkCleaned = sanitizeForkAndManeuverPhrase(stateStripped)
        val signageCleaned = cleanLeakedParenthesizedSignageAndCoSignedRoutes(
            forkCleaned.ifBlank { stateStripped }
        )
        val rawExpanded = expandCompoundSegments(signageCleaned)
        val rawSegments = if (rawExpanded.size > 1 && rawExpanded.any { !isStandaloneManeuverActionPhrase(it) }) {
            rawExpanded.filterNot { isStandaloneManeuverActionPhrase(it) }
        } else {
            rawExpanded
        }

        if (rawSegments.isEmpty()) {
            val fallbackText = stateStripped.ifBlank { trimmed }
            return FormattedRoadDisplay(
                plainText = fallbackText,
                tokens = listOf(RoadRenderToken.Text(fallbackText)),
                badges = emptyList()
            )
        }

        val hasRealNamedStreetSibling = !preserveHouseNumber && rawSegments.size > 1 && rawSegments.any { seg ->
            !BARE_ROUTE_NUMBER_SEGMENT_REGEX.matches(seg) &&
                parseSegment(seg, preserveHouseNumber = false)?.tier == SegmentTier.COMMON_STREET
        }
        val coSignedRouteSiblingNumbers = if (rawSegments.size > 1) {
            rawSegments.mapNotNull { seg ->
                if (BARE_ROUTE_NUMBER_SEGMENT_REGEX.matches(seg)) {
                    null
                } else {
                    parseSegment(seg, preserveHouseNumber = false)
                        ?.badge
                        ?.takeIf {
                            it.kind == RouteBadgeKind.US_HIGHWAY ||
                                it.kind == RouteBadgeKind.STATE_ROUTE
                        }
                        ?.routeNumber
                        ?.trim()
                        ?.uppercase(Locale.US)
                        ?.takeIf { it.isNotEmpty() }
                }
            }.toSet()
        } else {
            emptySet()
        }

        val parsed = ArrayList<ParsedSegment>(rawSegments.size)
        for (seg in rawSegments) {
            val bareMatch = BARE_ROUTE_NUMBER_SEGMENT_REGEX.matchEntire(seg)
            val candidate = if (bareMatch != null) {
                val routeNum = bareMatch.groupValues[1].uppercase(Locale.US)
                if (hasRealNamedStreetSibling || routeNum in coSignedRouteSiblingNumbers) {
                    val dir = abbreviateDirection(bareMatch.groupValues[2])
                    buildStateRouteSegment(stateCode = null, routeNum = routeNum, dir = dir)
                } else {
                    parseSegment(seg, preserveHouseNumber)
                }
            } else {
                parseSegment(seg, preserveHouseNumber)
            } ?: continue
            mergeOrAppendSegment(parsed, candidate)
        }

        if (parsed.isEmpty()) {
            val fallbackText = stateStripped.ifBlank { trimmed }
            return FormattedRoadDisplay(
                plainText = fallbackText,
                tokens = listOf(RoadRenderToken.Text(fallbackText)),
                badges = emptyList()
            )
        }

        val crossings = parsed.filter { it.tier == SegmentTier.CROSSING }
        val nonCrossingRoutes = parsed.filter {
            it.tier != SegmentTier.CROSSING && it.tier != SegmentTier.COMMON_STREET
        }
        val (primaryHighways, streetAfterCandidates) = nonCrossingRoutes.partition { seg ->
            seg.badge?.let { isShieldFirstBadgeKind(it.kind) } == true
        }
        val usHighways = streetAfterCandidates.filter { it.tier == SegmentTier.US_HIGHWAY }
        val otherRoutes = streetAfterCandidates.filter { it.tier != SegmentTier.US_HIGHWAY }
        val streetAfterRoutes = usHighways + otherRoutes
        val rawStreets = parsed.filter { it.tier == SegmentTier.COMMON_STREET }

        val primaryHighwayDirs = primaryHighways
            .mapNotNull { it.badge?.direction?.uppercase(Locale.US) }
            .toSet()

        val streets = if (primaryHighwayDirs.isNotEmpty()) {
            rawStreets.map { streetSeg ->
                val strippedPlain = stripRedundantTrailingCardinal(streetSeg.plainDisplay, primaryHighwayDirs)
                streetSeg.copy(
                    plainDisplay = strippedPlain,
                    dedupeKey = "street:${strippedPlain.lowercase(Locale.US)}"
                )
            }
        } else {
            rawStreets
        }

        // Two-Tier Ordering + Alias Dictionary First:
        // - Crossings first (accompanying highway shields follow as secondary badges)
        // - Interstates ONLY shield-first before local expressways / streets (via isShieldFirstBadgeKind)
        // - US Highways, State / County / Regional routes (e.g., US-1 N, NY-119, CH-153) place street name FIRST + shield
        val ordered: List<ParsedSegment> = when {
            crossings.isNotEmpty() -> crossings + primaryHighways + streetAfterRoutes + streets
            primaryHighways.isNotEmpty() -> primaryHighways + streets + streetAfterRoutes
            else -> streets + streetAfterRoutes
        }

        val deduplicatedOrdered = ArrayList<ParsedSegment>(ordered.size)
        val seenFinalKeys = HashSet<String>(ordered.size)
        for (seg in ordered) {
            if (seenFinalKeys.add(seg.plainDisplay.lowercase(Locale.US))) {
                deduplicatedOrdered.add(seg)
            }
        }

        val joinedPlainText = deduplicatedOrdered.joinToString(" • ") { it.plainDisplay }
        val plainText = joinedPlainText.ifBlank { stateStripped.ifBlank { trimmed } }
        val effectiveMaxBadges = if (supportsRouteShields) maxBadges.coerceAtLeast(0) else 0

        if (effectiveMaxBadges == 0 || joinedPlainText.isBlank()) {
            return FormattedRoadDisplay(
                plainText = plainText,
                tokens = if (plainText.isEmpty()) emptyList() else listOf(RoadRenderToken.Text(plainText)),
                badges = emptyList()
            )
        }

        val rawTokens = ArrayList<RoadRenderToken>(deduplicatedOrdered.size * 3)
        val emittedBadges = ArrayList<RouteBadgeToken>(effectiveMaxBadges)

        deduplicatedOrdered.forEachIndexed { index, seg ->
            if (index > 0) {
                rawTokens.add(RoadRenderToken.Text(" • "))
            }
            val badge = seg.badge
            if (badge != null && emittedBadges.size < effectiveMaxBadges) {
                rawTokens.add(RoadRenderToken.Badge(badge))
                emittedBadges.add(badge)
                if (seg.shieldSuffix.isNotEmpty()) {
                    rawTokens.add(RoadRenderToken.Text(" ${seg.shieldSuffix}"))
                }
            } else {
                rawTokens.add(RoadRenderToken.Text(seg.plainDisplay))
            }
        }

        val mergedTokens = mergeAdjacentTextTokens(rawTokens)
        return FormattedRoadDisplay(
            plainText = plainText,
            tokens = mergedTokens,
            badges = emittedBadges
        )
    }

    private fun expandCompoundSegments(text: String): List<String> {
        val cleanedText = cleanLeakedParenthesizedSignageAndCoSignedRoutes(text)
        if (cleanedText.isEmpty()) return emptyList()
        val initial = splitCommaAwareRouteCandidates(cleanedText)
        if (initial.isEmpty()) return emptyList()

        val result = ArrayList<String>(initial.size * 2)
        for (seg in initial) {
            val sanitizedSeg = sanitizeForkAndManeuverPhrase(seg).ifBlank { seg }
            result.addAll(splitEmbeddedRouteAndStreetSegment(sanitizedSeg))
        }
        return result
    }

    private fun splitEmbeddedRouteAndStreetSegment(seg: String, depth: Int = 0): List<String> {
        val cleaned = stripLeadingTheBeforeCorridor(normalizeWhitespace(seg))
        if (cleaned.isEmpty()) return emptyList()
        if (parseNonStreetRouteOrAliasSegment(cleaned) != null || depth >= 3) {
            return listOf(cleaned)
        }
        EMBEDDED_LEADING_ROUTE_TOKEN_REGEX.matchEntire(cleaned)?.let { m ->
            val routePart = normalizeWhitespace(m.groupValues[1])
            val streetPart = normalizeWhitespace(m.groupValues[2])
            if (isPlausibleSplitStreetRemainder(streetPart) &&
                !isStandaloneManeuverActionPhrase(streetPart) &&
                parseNonStreetRouteOrAliasSegment(routePart) != null
            ) {
                return listOf(routePart) + splitEmbeddedRouteAndStreetSegment(streetPart, depth + 1)
            }
        }
        EMBEDDED_TRAILING_ROUTE_TOKEN_REGEX.matchEntire(cleaned)?.let { m ->
            val streetPart = normalizeWhitespace(m.groupValues[1])
            val routePart = normalizeWhitespace(m.groupValues[2])
            if (isPlausibleSplitStreetRemainder(streetPart) &&
                !isStandaloneManeuverActionPhrase(streetPart) &&
                parseNonStreetRouteOrAliasSegment(routePart) != null
            ) {
                return splitEmbeddedRouteAndStreetSegment(streetPart, depth + 1) + listOf(routePart)
            }
        }
        return listOf(cleaned)
    }

    private fun isPlausibleSplitStreetRemainder(candidate: String): Boolean {
        if (candidate.isEmpty() || CARDINAL_ONLY_REST_REGEX.matches(candidate)) return false
        val lower = candidate.lowercase(Locale.US).trimEnd('.')
        if (lower in NON_STREET_ROUTE_MODIFIER_SET) return false
        return candidate.any { it.isLetter() }
    }

    private fun parseSegment(segmentRaw: String, preserveHouseNumber: Boolean): ParsedSegment? {
        val cleaned = normalizeWhitespace(segmentRaw)
        if (cleaned.isEmpty()) return null

        parseNonStreetRouteOrAliasSegment(cleaned)?.let { return it }

        // 9. Common Street / Local Expressway
        val streetFormatted = formatCommonStreetSegment(cleaned, preserveHouseNumber)
        if (streetFormatted.isEmpty()) return null
        return ParsedSegment(
            tier = SegmentTier.COMMON_STREET,
            badge = null,
            shieldSuffix = "",
            plainDisplay = streetFormatted,
            dedupeKey = "street:${streetFormatted.lowercase(Locale.US)}"
        )
    }

    private fun parseNonStreetRouteOrAliasSegment(cleaned: String): ParsedSegment? {
        if (cleaned.isEmpty()) return null

        // 1. Alias Dictionary First — 13 Tri-State Crossings ([TNL] / [BRG])
        matchNamedAlias(cleaned, CROSSING_ALIASES, SegmentTier.CROSSING)?.let { return it }

        // 2. Interstate (`I-*`)
        INTERSTATE_REGEX.matchEntire(cleaned)?.let { m ->
            val baseNum = m.groupValues[1].uppercase(Locale.US)
            val middleLetter = m.groupValues[2].uppercase(Locale.US)
            val rawDir = m.groupValues[3]
            val (routeNum, dir) = resolveNumberAndDirection(baseNum, middleLetter, rawDir)
            val dirSuffix = if (dir != null) " $dir" else ""
            val badge = RouteBadgeToken(
                badgeId = "US_INTERSTATE",
                kind = RouteBadgeKind.INTERSTATE,
                jurisdictionCode = "US",
                routeNumber = routeNum,
                direction = dir,
                plainPrefix = "I"
            )
            return ParsedSegment(
                tier = SegmentTier.INTERSTATE,
                badge = badge,
                shieldSuffix = "$routeNum$dirSuffix",
                plainDisplay = "I-$routeNum$dirSuffix",
                dedupeKey = "route:INTERSTATE:$routeNum"
            )
        }

        // 3. Canada Trans-Canada (`TCH`)
        CANADA_TRANS_CANADA_REGEX.matchEntire(cleaned)?.let { m ->
            val routeNum = m.groupValues[1].takeIf { it.isNotBlank() }?.uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[2])
            val dirSuffix = if (dir != null) " $dir" else ""
            val badge = RouteBadgeToken(
                badgeId = "CANADA_TCH",
                kind = RouteBadgeKind.CANADA_TRANS_CANADA,
                jurisdictionCode = "CA",
                routeNumber = routeNum,
                direction = dir,
                plainPrefix = "TCH"
            )
            val shieldSuffix = if (routeNum != null) "$routeNum$dirSuffix" else "TCH$dirSuffix"
            val plain = if (routeNum != null) "TCH $routeNum$dirSuffix" else "Trans-Canada Hwy$dirSuffix"
            return ParsedSegment(
                tier = SegmentTier.NON_INTERSTATE_ROUTE,
                badge = badge,
                shieldSuffix = shieldSuffix,
                plainDisplay = plain,
                dedupeKey = "route:CANADA_TCH:${routeNum.orEmpty()}"
            )
        }

        // 4. US Highway (`US-*`) — Street-first tier (shield rendered after named street)
        US_HIGHWAY_REGEX.matchEntire(cleaned)?.let { m ->
            val routeNum = m.groupValues[1].uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[2])
            val dirSuffix = if (dir != null) " $dir" else ""
            val badge = RouteBadgeToken(
                badgeId = "US_HIGHWAY",
                kind = RouteBadgeKind.US_HIGHWAY,
                jurisdictionCode = "US",
                routeNumber = routeNum,
                direction = dir,
                plainPrefix = "US"
            )
            return ParsedSegment(
                tier = SegmentTier.US_HIGHWAY,
                badge = badge,
                shieldSuffix = "$routeNum$dirSuffix",
                plainDisplay = "US-$routeNum$dirSuffix",
                dedupeKey = "route:US_HIGHWAY:$routeNum"
            )
        }

        // 5. County Route (`CH` / `CR` / `County Hwy/Route/Rd`)
        COUNTY_ROUTE_REGEX.matchEntire(cleaned)?.let { m ->
            val stateCode = m.groupValues[1].takeIf { it.isNotBlank() }?.uppercase(Locale.US)
            val routeNum = m.groupValues[2].uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[3])
            val dirSuffix = if (dir != null) " $dir" else ""
            val badge = RouteBadgeToken(
                badgeId = "US_COUNTY",
                kind = RouteBadgeKind.COUNTY_ROUTE,
                jurisdictionCode = stateCode,
                routeNumber = routeNum,
                direction = dir,
                plainPrefix = "CH"
            )
            return ParsedSegment(
                tier = SegmentTier.NON_INTERSTATE_ROUTE,
                badge = badge,
                shieldSuffix = "$routeNum$dirSuffix",
                plainDisplay = "CH $routeNum$dirSuffix",
                dedupeKey = "route:COUNTY:$routeNum"
            )
        }

        // 6. Canada Provincial Routes (`ON`, `QC`, `BC`, `AB`, `MB`, `SK`, `NS`, `NB`, `NL`, `PE`)
        CANADA_FULL_PROVINCIAL_REGEX.matchEntire(cleaned)?.let { m ->
            val provName = normalizeWhitespace(m.groupValues[1]).lowercase(Locale.US)
            val provCode = CANADA_PROVINCE_NAME_TO_CODE[provName]
            if (provCode != null) {
                val routeNum = m.groupValues[2].uppercase(Locale.US)
                val dir = abbreviateDirection(m.groupValues[3])
                return buildCanadaProvincialSegment(provCode, routeNum, dir)
            }
        }
        CANADA_CODE_PROVINCIAL_REGEX.matchEntire(cleaned)?.let { m ->
            val provCode = m.groupValues[1].uppercase(Locale.US)
            val routeNum = m.groupValues[2].uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[3])
            return buildCanadaProvincialSegment(provCode, routeNum, dir)
        }
        QUEBEC_AUTOROUTE_REGEX.matchEntire(cleaned)?.let { m ->
            val routeNum = m.groupValues[1].uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[2])
            return buildCanadaProvincialSegment("QC", routeNum, dir)
        }

        // 7. US State / DC Routes (explicit state name, state code, or generic SR/State Route/FM/Loop)
        FULL_US_STATE_ROUTE_REGEX.matchEntire(cleaned)?.let { m ->
            val stateName = normalizeWhitespace(m.groupValues[1]).lowercase(Locale.US)
            val stateCode = FULL_US_STATE_TO_CODE[stateName]
            if (stateCode != null) {
                val baseNum = m.groupValues[2].uppercase(Locale.US)
                val middleLetter = m.groupValues[3].uppercase(Locale.US)
                val rawDir = m.groupValues[4]
                val (routeNum, dir) = resolveNumberAndDirection(baseNum, middleLetter, rawDir)
                return buildStateRouteSegment(stateCode, routeNum, dir)
            }
        }
        CODE_US_STATE_ROUTE_REGEX.matchEntire(cleaned)?.let { m ->
            val stateCode = m.groupValues[1].uppercase(Locale.US)
            val routeNum = m.groupValues[2].uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[3])
            return buildStateRouteSegment(stateCode, routeNum, dir)
        }
        GENERIC_STATE_ROUTE_REGEX.matchEntire(cleaned)?.let { m ->
            val routeNum = m.groupValues[1].uppercase(Locale.US)
            val dir = abbreviateDirection(m.groupValues[2])
            val stateCode = when {
                cleaned.startsWith("FM ", ignoreCase = true) ||
                    cleaned.startsWith("RM ", ignoreCase = true) ||
                    cleaned.startsWith("Farm to Market", ignoreCase = true) ||
                    cleaned.startsWith("Ranch to Market", ignoreCase = true) -> "TX"
                else -> null
            }
            return buildStateRouteSegment(stateCode, routeNum, dir)
        }

        // 8. Selective Regional Parkways & Toll Roads
        matchNamedAlias(cleaned, REGIONAL_PARKWAY_AND_TOLL_ALIASES, SegmentTier.NON_INTERSTATE_ROUTE)?.let {
            return it
        }

        return null
    }

    private fun matchNamedAlias(
        cleaned: String,
        specs: List<NamedAliasSpec>,
        tier: SegmentTier
    ): ParsedSegment? {
        val candidateWithoutArticle = normalizeWhitespace(LEADING_THE_ARTICLE_REGEX.replace(cleaned, ""))
        for (spec in specs) {
            val match = spec.pattern.matchEntire(cleaned)
                ?: (if (candidateWithoutArticle.isNotEmpty() && candidateWithoutArticle != cleaned) {
                    spec.pattern.matchEntire(candidateWithoutArticle)
                } else {
                    null
                })
                ?: continue
            val dir = abbreviateDirection(match.groupValues.getOrNull(1))
            val dirSuffix = if (dir != null) " $dir" else ""
            val badge = RouteBadgeToken(
                badgeId = spec.badgeId,
                kind = spec.kind,
                jurisdictionCode = spec.jurisdictionCode,
                routeNumber = null,
                direction = dir,
                plainPrefix = spec.plainPrefix
            )
            return ParsedSegment(
                tier = tier,
                badge = badge,
                shieldSuffix = "${spec.shieldLabel}$dirSuffix",
                plainDisplay = "${spec.plainLabel}$dirSuffix",
                dedupeKey = "alias:${spec.kind.name}:${spec.shieldLabel}"
            )
        }
        return null
    }

    private fun buildStateRouteSegment(
        stateCode: String?,
        routeNum: String,
        dir: String?
    ): ParsedSegment {
        val dirSuffix = if (dir != null) " $dir" else ""
        val badgeId = if (stateCode != null) "US_STATE_$stateCode" else "US_STATE"
        val plainPrefix = stateCode ?: "SR"
        val plainDisplay = if (stateCode != null) "$stateCode-$routeNum$dirSuffix" else "SR $routeNum$dirSuffix"
        val badge = RouteBadgeToken(
            badgeId = badgeId,
            kind = RouteBadgeKind.STATE_ROUTE,
            jurisdictionCode = stateCode,
            routeNumber = routeNum,
            direction = dir,
            plainPrefix = plainPrefix
        )
        return ParsedSegment(
            tier = SegmentTier.NON_INTERSTATE_ROUTE,
            badge = badge,
            shieldSuffix = "$routeNum$dirSuffix",
            plainDisplay = plainDisplay,
            dedupeKey = "route:STATE:$routeNum"
        )
    }

    private fun buildCanadaProvincialSegment(
        provCode: String,
        routeNum: String,
        dir: String?
    ): ParsedSegment {
        val dirSuffix = if (dir != null) " $dir" else ""
        val badge = RouteBadgeToken(
            badgeId = "CANADA_PROV_$provCode",
            kind = RouteBadgeKind.CANADA_PROVINCIAL,
            jurisdictionCode = provCode,
            routeNumber = routeNum,
            direction = dir,
            plainPrefix = provCode
        )
        return ParsedSegment(
            tier = SegmentTier.NON_INTERSTATE_ROUTE,
            badge = badge,
            shieldSuffix = "$routeNum$dirSuffix",
            plainDisplay = "$provCode-$routeNum$dirSuffix",
            dedupeKey = "route:CANADA_$provCode:$routeNum"
        )
    }

    private fun resolveNumberAndDirection(
        baseNum: String,
        middleLetter: String,
        rawDir: String
    ): Pair<String, String?> {
        val explicitDir = abbreviateDirection(rawDir)
        if (middleLetter.isEmpty()) {
            return baseNum to explicitDir
        }
        val isSingleCardinal = middleLetter == "N" || middleLetter == "S" ||
            middleLetter == "E" || middleLetter == "W"
        return if (explicitDir == null && isSingleCardinal) {
            baseNum to middleLetter
        } else {
            "$baseNum$middleLetter" to explicitDir
        }
    }

    internal fun areCoSignedEquivalentRouteBadges(
        first: RouteBadgeToken,
        second: RouteBadgeToken
    ): Boolean {
        val (usBadge, stateBadge) = when {
            first.kind == RouteBadgeKind.US_HIGHWAY && second.kind == RouteBadgeKind.STATE_ROUTE -> first to second
            first.kind == RouteBadgeKind.STATE_ROUTE && second.kind == RouteBadgeKind.US_HIGHWAY -> second to first
            else -> return false
        }
        val usNum = usBadge.routeNumber?.trim()?.uppercase(Locale.US).orEmpty()
        val stateNum = stateBadge.routeNumber?.trim()?.uppercase(Locale.US).orEmpty()
        if (usNum.isEmpty() || usNum != stateNum) return false

        val usDir = usBadge.direction?.trim()?.takeIf { it.isNotEmpty() }
        val stateDir = stateBadge.direction?.trim()?.takeIf { it.isNotEmpty() }
        if (usDir != null && stateDir != null && !usDir.equals(stateDir, ignoreCase = true)) {
            return false
        }

        val isGenericStateBadge = stateBadge.jurisdictionCode.isNullOrBlank()
        val hasAlphaBranchSuffix = usNum.any { it.isDigit() } && usNum.last().isLetter()
        return isGenericStateBadge || hasAlphaBranchSuffix
    }

    private fun mergeOrAppendSegment(list: MutableList<ParsedSegment>, candidate: ParsedSegment) {
        val existingIdx = list.indexOfFirst { existing ->
            isEquivalentSegment(existing, candidate)
        }
        if (existingIdx < 0) {
            list.add(candidate)
            return
        }
        val existing = list[existingIdx]
        val existingBadge = existing.badge
        val candidateBadge = candidate.badge
        if (existingBadge == null || candidateBadge == null) {
            return
        }
        if (areCoSignedEquivalentRouteBadges(existingBadge, candidateBadge)) {
            val usSegment = if (existingBadge.kind == RouteBadgeKind.US_HIGHWAY) existing else candidate
            val usBadge = usSegment.badge!!
            val otherBadge = if (usSegment === existing) candidateBadge else existingBadge
            var mergedDir = usBadge.direction?.trim()?.takeIf { it.isNotEmpty() }
                ?: otherBadge.direction?.trim()?.takeIf { it.isNotEmpty() }
            val normalizedNum = (usBadge.routeNumber ?: otherBadge.routeNumber)
                ?.trim()
                ?.uppercase(Locale.US)
                .orEmpty()
            var mergedBadge = usBadge.copy(
                badgeId = "US_HIGHWAY",
                kind = RouteBadgeKind.US_HIGHWAY,
                jurisdictionCode = "US",
                routeNumber = normalizedNum,
                direction = mergedDir,
                plainPrefix = "US"
            )
            val iter = list.listIterator(existingIdx + 1)
            while (iter.hasNext()) {
                val extraBadge = iter.next().badge
                if (extraBadge != null && areCoSignedEquivalentRouteBadges(mergedBadge, extraBadge)) {
                    if (mergedDir == null) {
                        val extraDir = extraBadge.direction?.trim()?.takeIf { it.isNotEmpty() }
                        if (extraDir != null) {
                            mergedDir = extraDir
                            mergedBadge = mergedBadge.copy(direction = mergedDir)
                        }
                    }
                    iter.remove()
                }
            }
            val usBase = usSegment.copy(
                tier = SegmentTier.US_HIGHWAY,
                dedupeKey = "route:US_HIGHWAY:$normalizedNum"
            )
            list[existingIdx] = rebuildSegmentFromBadge(usBase, mergedBadge)
            return
        }
        // Merge jurisdiction & direction preferring the more specific shield
        val preferredJurisdiction = existingBadge.jurisdictionCode ?: candidateBadge.jurisdictionCode
        val preferredDir = existingBadge.direction ?: candidateBadge.direction
        val candidateMoreSpecific =
            (existingBadge.jurisdictionCode == null && candidateBadge.jurisdictionCode != null) ||
                (existingBadge.direction == null && candidateBadge.direction != null)
        val base = if (candidateMoreSpecific) candidate else existing
        val mergedBadge = base.badge!!.copy(
            jurisdictionCode = preferredJurisdiction,
            direction = preferredDir,
            badgeId = if (base.badge.kind == RouteBadgeKind.STATE_ROUTE && preferredJurisdiction != null) {
                "US_STATE_$preferredJurisdiction"
            } else {
                base.badge.badgeId
            },
            plainPrefix = if (base.badge.kind == RouteBadgeKind.STATE_ROUTE && preferredJurisdiction != null) {
                preferredJurisdiction
            } else {
                base.badge.plainPrefix
            }
        )
        val rebuilt = rebuildSegmentFromBadge(base, mergedBadge)
        list[existingIdx] = rebuilt
    }

    private fun isEquivalentSegment(a: ParsedSegment, b: ParsedSegment): Boolean {
        val ba = a.badge
        val bb = b.badge
        if (ba != null && bb != null && areCoSignedEquivalentRouteBadges(ba, bb)) {
            return true
        }
        if (a.dedupeKey != b.dedupeKey) return false
        if (ba != null && bb != null) {
            if (ba.kind == RouteBadgeKind.STATE_ROUTE &&
                ba.jurisdictionCode != null &&
                bb.jurisdictionCode != null &&
                !ba.jurisdictionCode.equals(bb.jurisdictionCode, ignoreCase = true)
            ) {
                return false
            }
            if (ba.direction != null &&
                bb.direction != null &&
                !ba.direction.equals(bb.direction, ignoreCase = true)
            ) {
                return false
            }
        }
        return true
    }

    private fun rebuildSegmentFromBadge(base: ParsedSegment, merged: RouteBadgeToken): ParsedSegment {
        val dirSuffix = if (merged.direction != null) " ${merged.direction}" else ""
        val num = merged.routeNumber
        return when (merged.kind) {
            RouteBadgeKind.INTERSTATE -> base.copy(
                badge = merged,
                shieldSuffix = "${num.orEmpty()}$dirSuffix",
                plainDisplay = "I-${num.orEmpty()}$dirSuffix"
            )
            RouteBadgeKind.US_HIGHWAY -> base.copy(
                badge = merged,
                shieldSuffix = "${num.orEmpty()}$dirSuffix",
                plainDisplay = "US-${num.orEmpty()}$dirSuffix"
            )
            RouteBadgeKind.STATE_ROUTE -> {
                val state = merged.jurisdictionCode
                base.copy(
                    badge = merged,
                    shieldSuffix = "${num.orEmpty()}$dirSuffix",
                    plainDisplay = if (state != null) "$state-${num.orEmpty()}$dirSuffix" else "SR ${num.orEmpty()}$dirSuffix"
                )
            }
            RouteBadgeKind.COUNTY_ROUTE -> base.copy(
                badge = merged,
                shieldSuffix = "${num.orEmpty()}$dirSuffix",
                plainDisplay = "CH ${num.orEmpty()}$dirSuffix"
            )
            RouteBadgeKind.CANADA_TRANS_CANADA -> base.copy(
                badge = merged,
                shieldSuffix = if (num != null) "$num$dirSuffix" else "TCH$dirSuffix",
                plainDisplay = if (num != null) "TCH $num$dirSuffix" else "Trans-Canada Hwy$dirSuffix"
            )
            RouteBadgeKind.CANADA_PROVINCIAL -> {
                val prov = merged.jurisdictionCode ?: merged.plainPrefix
                base.copy(
                    badge = merged,
                    shieldSuffix = "${num.orEmpty()}$dirSuffix",
                    plainDisplay = "$prov-${num.orEmpty()}$dirSuffix"
                )
            }
            else -> {
                val suffixNoDir = base.shieldSuffix.removeSuffix(" ${base.badge?.direction.orEmpty()}").trim()
                val plainNoDir = base.plainDisplay.removeSuffix(" ${base.badge?.direction.orEmpty()}").trim()
                base.copy(
                    badge = merged,
                    shieldSuffix = "$suffixNoDir$dirSuffix",
                    plainDisplay = "$plainNoDir$dirSuffix"
                )
            }
        }
    }

    private fun formatCommonStreetSegment(segmentRaw: String, preserveHouseNumber: Boolean): String {
        val streetOnly = normalizeWhitespace(segmentRaw.substringBefore(","))
        if (streetOnly.isEmpty()) return ""

        val processedHouse = if (preserveHouseNumber) {
            AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(
                streetNumber = null,
                streetName = null,
                streetNameAndNumber = streetOnly
            ) ?: streetOnly
        } else {
            val withoutLeading = LEADING_HOUSE_NUMBER_REGEX.matchEntire(streetOnly)?.let { m ->
                val rest = m.groupValues[2].trim()
                if (rest.isNotEmpty() && !CARDINAL_ONLY_REST_REGEX.matches(rest)) {
                    rest
                } else {
                    streetOnly
                }
            } ?: streetOnly
            TRAILING_HOUSE_NUMBER_REGEX.matchEntire(withoutLeading)?.let { m ->
                val prefix = m.groupValues[1].trim()
                if (prefix.isNotEmpty() && !AddressDisplayFormatter.isHighwayOrRoutePrefix(prefix)) {
                    prefix
                } else {
                    withoutLeading
                }
            } ?: withoutLeading
        }

        return abbreviateRoadWords(processedHouse)
    }

    /**
     * Applies deterministic whole-word abbreviations for route prefixes, road types, street
     * suffixes, and standalone cardinals while preserving Title/Mixed-Case on proper street words.
     */
    internal fun abbreviateRoadWords(raw: String): String {
        var result = normalizeWhitespace(raw)
        if (result.isEmpty()) return ""
        for ((regex, replacement) in ABBREV_RULES) {
            result = regex.replace(result, replacement)
        }
        return abbreviateStandaloneCardinals(result)
    }

    private fun abbreviateStandaloneCardinals(text: String): String {
        val tokens = text.split(' ').filter { it.isNotEmpty() }
        if (tokens.size <= 1) return text

        val output = ArrayList<String>(tokens.size)
        for (i in tokens.indices) {
            val token = tokens[i]
            val lower = token.lowercase(Locale.US)
            val abbrev = CARDINAL_WORD_MAP[lower]
            val isFullWordCardinal = abbrev != null && lower.length > 2
            val isShortCardinal = abbrev != null && lower.length <= 2

            if (isShortCardinal && i == tokens.lastIndex) {
                output.add(abbrev!!)
            } else if (isFullWordCardinal) {
                val isTrailing = i == tokens.lastIndex
                val nextLower = tokens.getOrNull(i + 1)?.lowercase(Locale.US)
                val isSoleNameBeforeSuffix =
                    i == 0 && tokens.size == 2 && nextLower != null && nextLower in STREET_SUFFIX_SET
                val isHouseNumberBeforeSoleName =
                    i == 1 && tokens.size == 3 &&
                        tokens[0].firstOrNull()?.isDigit() == true &&
                        nextLower != null && nextLower in STREET_SUFFIX_SET
                if (isTrailing || (!isSoleNameBeforeSuffix && !isHouseNumberBeforeSoleName)) {
                    output.add(abbrev!!)
                } else {
                    output.add(token)
                }
            } else {
                output.add(token)
            }
        }
        return output.joinToString(" ")
    }

    private fun stripRedundantTrailingCardinal(
        streetName: String,
        interstateDirs: Set<String>
    ): String {
        val match = TRAILING_CARDINAL_WORD_REGEX.matchEntire(streetName) ?: return streetName
        val base = match.groupValues[1].trim()
        val trailingDir = abbreviateDirection(match.groupValues[2]) ?: return streetName
        return if (base.isNotEmpty() && trailingDir in interstateDirs) base else streetName
    }

    private fun mergeAdjacentTextTokens(tokens: List<RoadRenderToken>): List<RoadRenderToken> {
        if (tokens.isEmpty()) return emptyList()
        val merged = ArrayList<RoadRenderToken>(tokens.size)
        val pendingText = StringBuilder()

        fun flushText() {
            if (pendingText.isNotEmpty()) {
                merged.add(RoadRenderToken.Text(pendingText.toString()))
                pendingText.setLength(0)
            }
        }

        for (token in tokens) {
            when (token) {
                is RoadRenderToken.Text -> pendingText.append(token.text)
                is RoadRenderToken.Badge -> {
                    flushText()
                    merged.add(token)
                }
            }
        }
        flushText()
        return merged
    }
}
