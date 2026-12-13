package bd.desertfox.lightchat

/** v0.8.0: built-in catalog of free-tier OpenAI-compatible providers.
 *  Names and base URLs come from the decoded FreeLLMAPI provider catalog
 *  (Dec 2026 bundle audit); the free-tier figures are each provider's own
 *  published terms and may change. Keys are entered per provider by the
 *  user and never leave the device. */
object FreeCatalog {
    class Entry(val name: String, val baseUrl: String, val signup: String, val note: String)

    val ENTRIES = listOf(
        Entry("Groq", "https://api.groq.com/openai/v1", "console.groq.com/keys", "fast Llama/GPT-OSS free tier"),
        Entry("Cerebras", "https://api.cerebras.ai/v1", "cloud.cerebras.ai", "very fast free tier, no card"),
        Entry("Mistral", "https://api.mistral.ai/v1", "console.mistral.ai/api-keys", "free experiment tier"),
        Entry("Cohere", "https://api.cohere.ai/compatibility/v1", "dashboard.cohere.com/api-keys", "trial key, no card"),
        // P2-35: the OpenAI-compatible surface is /v1beta/openai — the old
        // /v1beta base hit the native REST API, so OpenAI-format calls
        // (models, chat/completions) missed. Verified live Dec 2026.
        Entry("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "aistudio.google.com/apikey", "free tier with daily limits"),
        Entry("SiliconFlow", "https://api.siliconflow.com/v1", "cloud.siliconflow.com", "free Qwen/DeepSeek models"),
        Entry("ModelScope", "https://api-inference.modelscope.cn/v1", "modelscope.cn", "2,000 free calls/day"),
        Entry("LLM7", "https://api.llm7.io/v1", "llm7.io", "free community endpoint - no key needed"),
        Entry("Airforce", "https://api.airforce/v1", "api.airforce", "free community endpoint - no key needed"),
        Entry("Cloud", "https://api.clod.io/v1", "clod.io", "100 requests/day, no card"),
        Entry("Waterfall", "https://api.getwaterfall.org/v1", "getwaterfall.org", "free tier"),
        Entry("Septor", "https://api.septorlabs.com/v1", "septorlabs.com", "free tier"),
        Entry("Lucidity", "https://composite.lucidity.sh/v1", "lucidity.sh", "free tier"),
        Entry("Logfare", "https://logfare.ai/v1", "logfare.ai", "free tier"),
        Entry("NovAI", "https://aiapi-pro.com/v1", "aiapi-pro.com/free/index.html", "10 free-model calls/day, 5 RPM"),
        Entry("Ainative", "https://api.ainative.studio/api/v1", "ainative.studio", "free tier"),
        Entry("AnyAPI", "https://api.anyapi.ai/v1", "anyapi.ai", "free tier"),
        Entry("Apinex", "https://api.apinex.bond/v1", "apinex.bond", "free tier"),
        Entry("BlockRun", "https://api.blockrun.ai/v1", "blockrun.ai", "free tier"),
        Entry("Inferbase", "https://api.inferbase.ai/v1", "inferbase.ai", "free tier"),
        Entry("IteraCompute", "https://api.iteracompute.com/v1", "iteracompute.com", "free tier"),
        Entry("JamaiBase", "https://api.jamaibase.com/api/v1", "jamaibase.com", "3M tokens/month; PAT + project ID fields"),
        Entry("Keenable", "https://api.keenable.ai/v1", "keenable.ai", "free tier"),
        Entry("Kilo", "https://api.kilo.ai/api/gateway/v1", "kilo.ai", "free gateway - kilo-auto/free needs no key"),
        Entry("BlazeAPI", "https://api.blazeapi.org/paid/v1", "blazeapi.org/pricing", "200k tokens/day after email verify"),
        Entry("Router9", "https://api.router9.com/v1", "router9.com", "monthly free credits"),
        Entry("Routeway", "https://api.routeway.ai/v1", "routeway.ai", "200 requests/day, 5 RPM"),
        Entry("OrcaRouter", "https://api.orcarouter.ai/v1", "orcarouter.ai", "free models need an aged GitHub link"),
        Entry("Outcrawl", "https://api.outcrawl.ai/v1", "outcrawl.ai", "free tier"),
        Entry("Parallel", "https://api.parallel.ai/v1", "parallel.ai", "free tier"),
        Entry("PowerTokens", "https://api.powertokens.ai/v1", "powertokens.ai", "GLM Flash free; busy at times"),
        Entry("Reka", "https://api.reka.ai/v1", "reka.ai", "free tier"),
        Entry("Sail", "https://api.sailresearch.com/v1", "sailresearch.com", "free tier"),
        Entry("Sea-Lion", "https://api.sea-lion.ai/v1", "sea-lion.ai", "SEA-language models, free"),
        Entry("SimpleLLM", "https://api.simplellm.eu/v1", "app.simplellm.eu", "$1/month shared free plan"),
        Entry("Unorouter", "https://api.unorouter.com/v1", "unorouter.com", "free tier"),
        Entry("Moondream", "https://api.moondream.ai/v1", "moondream.ai", "small vision model, free"),
        Entry("OpenTyphoon", "https://api.opentyphoon.ai/v1", "opentyphoon.ai", "Thai-language models, free"),
        Entry("LongCat", "https://api.longcat.chat/openai/v1", "longcat.chat", "free tier"),
        Entry("Nabh", "https://api.nabh.cloud/v1", "app.nabh.cloud", "50 credits/month; GPT OSS 20B"),
        Entry("Gizmo", "https://api.gizmoplatforms.com/api/v1", "gizmoplatforms.com", "free tier"),
        Entry("Bazaarlink", "https://bazaarlink.ai/api/v1", "bazaarlink.ai", "free tier"),
        Entry("Agnes", "https://apihub.agnes-ai.com/v1", "agnes-ai.com", "free tier"),
        Entry("ElectronHub", "https://api.electronhub.ai/v1", "app.electronhub.ai", "$0.25/week free credits"),
        Entry("Aclide", "https://aclide.com/v1", "aclide.com", "free tier"),
        Entry("NVIDIA", "https://integrate.api.nvidia.com/v1", "build.nvidia.com", "free credits for hosted models"),
        Entry("AionLabs", "https://api.aionlabs.ai/v1", "aionlabs.ai", "free tier"),
        Entry("B.AI", "https://api.b.ai/v1", "b.ai", "promo credits on launch models"),
        Entry("KiosAPI", "https://api.kiosapi.id/v1", "kiosapi.id", "50 requests/day, 5 RPM"),
        Entry("APINavy", "https://api.navy/v1", "api.navy", "free community endpoint"),
        Entry("Xkiro", "https://api.xkiro.com/v1", "xkiro.com", "free tier"),
        Entry("FreeInference", "https://freeinference.org/v1", "freeinference.org", "free tier"),
        Entry("FreeModel", "https://freemodel.in/v1", "freemodel.in", "free tier"),
        Entry("Kenari", "https://kenari.id/v1", "kenari.id/en/docs/free-models", "50 successful requests/day, 5 RPM"),
        Entry("LLMTR", "https://llmtr.com/v1", "llmtr.com", "free tier"),
        Entry("AI Horde", "https://oai.aihorde.net/v1", "aihorde.net", "keyless anon key works; slow queue"),
        Entry("OVH AI", "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1", "endpoints.ai.cloud.ovh.net", "needs a free OVH project key"),
        Entry("AMD Radeon", "https://developer.amd.com.cn/radeon/api/v1", "developer.amd.com.cn", "free tier"),
    )
}
