package com.prism.launcher.aether

import com.prism.core.PrismPlatform

/**
 * Every constant AetherCortex exposes as a `--flag` in Python (see `config/constants.py`),
 * mirrored here so the same knob can be set from Aether's mobile settings screen.
 *
 * WHY EXHAUSTIVE, NOT CURATED (unlike [com.prism.launcher.nora.NoraTuning]). AetherCortex's
 * Python side made every constant a CLI flag rather than a hand-picked subset, so the Kotlin
 * mirror follows the same policy for the same reason: parity between the two platforms' knobs
 * is the point, and a curated subset here would silently reintroduce the asymmetry the Python
 * side was built to remove. Ranges below are therefore mechanically derived guards against a
 * fat-fingered value, not hand-tuned per-parameter bounds the way Nora's are -- see each
 * `Param`'s `detail` for the originating `--flag` name if you need the exact Python semantics.
 *
 * Same [Param] / [PARAMS] / [GROUPS] / persistence shape as `NoraTuning`, so the settings-UI
 * rendering code (`tuningRow`) is reusable as-is.
 */
object AetherTuning {

    class Param(
        val key: String,
        val group: String,
        val label: String,
        val detail: String,
        val min: Float,
        val max: Float,
        val isInt: Boolean,
        val read: () -> Float,
        val write: (Float) -> Unit,
        val enabled: () -> Boolean = { true }
    ) {
        fun display(): String =
            if (isInt) read().toInt().toString() else trimFloat(read())

        fun apply(raw: String): Boolean {
            val v = raw.trim().toFloatOrNull() ?: return false
            write(v.coerceIn(min, max))
            return true
        }

        private fun trimFloat(v: Float): String {
            val s = "%.6f".format(v).trimEnd('0').trimEnd('.')
            return if (s.isEmpty() || s == "-") "0" else s
        }
    }

    /** A text-valued constant (paths, URLs, keys) -- Aether's equivalent doesn't fit [Param]. */
    class StringParam(
        val key: String,
        val group: String,
        val label: String,
        val detail: String,
        val read: () -> String,
        val write: (String) -> Unit
    )

    // ── Fields (generated from config/constants.py by AetherCortex's tools/gen_kotlin_tuning.py;
    //    edit the Python and regenerate rather than editing these) ──────────────────────────

    // STDP / synaptic plasticity
    var stdpLearningRate = 0.0001f
    var stdpDecay = 1e-05f
    var stdpMetabolicTax = 0.0f
    var stdpDopamineDefault = 1.0f
    var pruneThreshold = 0.005f
    var growThreshold = 0.1f
    var permanenceLock = 0.2f
    var permanenceFreeze = 0.95f
    var hebbianTagThreshold = 0.5f
    var hebbianProtectFactor = 0.1f
    var metabolicTaxDecayMult = 0.005f
    var myelinDopamineThreshold = 1.5f
    var myelinGrowthRateDense = 0.25f
    var myelinGrowthRateConv = 0.05f
    var myelinGrowthRateRecurrent = 0.05f
    var forgetDopamineThreshold = 0.5f
    var forgetRateDense = 0.002f
    var forgetRateConv = 0.001f
    var forgetRateRecurrent = 0.001f
    var homeostaticWeightBudgetDense = 30.0f
    var homeostaticWeightBudgetConv = 15.0f

    // Facilitation
    var facilitationUDecayDense = 0.9f
    var facilitationUDecayConv = 0.95f
    var facilitationXRecovery = 0.98f
    var facilitationUIncrement = 0.3f
    var facilitationDynamicGain = 2.0f

    // Dense/LIF membrane dynamics
    var denseResetMultiplier = 2.0f
    var denseThresholdJump = 0.5f
    var denseThresholdDecay = 0.9f
    var denseLateralInhibition = 0.55f
    var denseMembraneClip = 10.0f
    var denseHabituationBlend = 0.9f
    var denseHabituationDecay = 0.1f
    var denseDarkInputSkip = 0.0001f
    var denseHabituationGainDefault = 0.85f

    // Conv membrane dynamics
    var convHabituationGainDefault = 0.4f
    var convBlurKernel = 3
    var convBlurWeight = 0.25f
    var convResetMultiplier = 2.0f
    var convThresholdJump = 0.5f
    var convThresholdDecay = 0.9f
    var convHabituationNoise = 0.001f
    var convHabituationBlend = 0.999f
    var convHabituationDecay = 0.001f

    // Recurrent membrane dynamics
    var recurrentHabituationGainDefault = 0.85f
    var recurrentLateralInhibition = 0.25f
    var recurrentResetMultiplier = 3.5f
    var recurrentThresholdJump = 1.2f
    var recurrentThresholdDecay = 0.9f
    var recurrentHabituationBlend = 0.9f
    var recurrentHabituationDecay = 0.1f

    // Deconv membrane dynamics
    var deconvHabituationGainDefault = 0.85f
    var deconvBlurKernel = 3
    var deconvBlurWeight = 0.25f
    var deconvResetMultiplier = 3.5f
    var deconvThresholdJump = 1.2f
    var deconvThresholdDecay = 0.9f

    // SubCortexNetwork
    var subcortexHabituationGainDefault = 0.85f

    // Hippocampus
    var hippocampusBeta = 0.8f
    var hippocampusThreshold = 0.25f
    var hippocampusNoiseStd = 0.1f
    var hippocampusResetMultiplier = 3.5f
    var hippocampusFatigueIncrement = 3.0f
    var hippocampusThresholdDecay = 0.95f
    var hippocampusFastweightBlend = 0.99f
    var hippocampusFastweightRate = 0.01f

    // Basal ganglia
    var basalGangliaThreshold = 1.0f
    var basalGangliaGateThresholdInit = 0.1f
    var basalGangliaResetMultiplier = 5.0f
    var basalGangliaThresholdJump = 2.0f
    var basalGangliaThresholdDecay = 0.9f

    // Amygdala
    var amygdalaThreshold = 1.0f
    var amygdalaBeta = 0.5f
    var amygdalaSaliencyInit = 0.05f
    var amygdalaBaselineFear = 0.05f
    var amygdalaSaliencyBlend = 0.9f
    var amygdalaResetMultiplier = 2.0f
    var amygdalaFearBlend = 0.95f

    // Cerebellum
    var cerebellumThreshold = 0.1f
    var cerebellumBeta = 0.99f
    var cerebellumResetMultiplier = 0.8f
    var cerebellumThresholdJump = 0.1f
    var cerebellumThresholdDecay = 0.9f

    // Surrogate gradient
    var surrogateGamma = 2.0f

    // Connectome
    var connectomeThreshold = 0.05f
    var brocaWtaK = 2
    var brocaThresholdDecay = 0.45f
    var lexicalSelfInhibition = 2.5f
    var lexicalTraceDecay = 0.35f
    var temporalPersistence = 0.1f
    var vwfaThreshold = 0.2f
    var vwfaPersistence = 0.1f
    var connectomeHippocampusThreshold = 0.1f
    var prefrontalThreshold = 0.05f
    var connectomeBasalGangliaThreshold = 0.2f
    var frontalLanguageThreshold = 0.05f
    var frontalLanguagePersistence = 0.1f
    var dopamineInit = 1.0f
    var pupilInit = 0.5f
    var pupilMin = 0.05f
    var pupilMax = 0.65f
    var pupilContractTrigger = 0.1f
    var pupilContractStep = 0.08f
    var pupilDilateTrigger = 0.02f
    var pupilDilateStep = 0.05f
    var pfcFeedbackGain = 0.05f
    var brocaFeedbackGain = 0.5f
    var internalVoiceMix = 0.1f
    var basalGangliaOverdrive = 1.5f
    var regionalTargetVisual = 0.1f
    var regionalTargetTemporal = 0.08f
    var regionalTargetParietal = 0.08f
    var regionalTargetExecutive = 0.05f
    var regionalTargetBroca = 0.05f
    var regionalTargetHippocampus = 0.15f
    var regionalTargetMotorStrip = 0.1f
    var regionalTargetFallback = 0.08f
    var homeostaticDriftRate = 0.02f
    var homeostaticDriftClip = 0.05f
    var regionalThresholdFloor = 0.01f
    var regionalThresholdCeiling = 3.0f
    var gatingDecayRate = -10.0f
    var gatingActivityBaseline = 0.15f

    // Tokenizer
    var tokenizerVisualDim = 1024
    var tokenizerAuditoryDim = 472
    var textCanvasH = 128
    var textCanvasW = 128
    var textFontScale = 1.3f
    var textThickness = 3
    var tokenizerTimeSteps = 60
    var textSlotSteps = 2
    var dialogueListenSlots = 10
    var forwardChunkSteps = 2
    var ctrlSpikeAmplitude = 1.0f
    var frameAmplitude = 1.0f
    var trainerControlLossWeight = 1.0f
    var textPadWeight = 0.05f
    var trainerPredictionLossWeight = 1.0f
    var trainerWordLossWeight = 4.0f
    var trainerGradClip = 1.0f
    var wordBandLow = 344
    var wordBandWidth = 128
    var wordPersistenceDecay = 0.75f
    var dialogueTimeSteps = 40
    var hippocampusSalienceGate = 1.0f
    var textSaccadeCanvasW = 384

    // Motor decoder
    var decoderVisualShapeC = 3
    var decoderVisualShapeH = 128
    var decoderVisualShapeW = 128
    var decoderMotorGain = 1.0f
    var decoderVideoFps = 5
    var decoderVideoUpscale = 256
    var decoderPhosphorPrevWeight = 0.75f
    var decoderPhosphorNewWeight = 0.8f
    var decoderBurstThreshold = 4.0f
    var decoderSlotMinRate = 0.05f
    var decoderAsciiLow = 32
    var decoderAsciiHigh = 127
    var decoderWtaThreshold = 0.5f
    var decoderBurstMinActivity = 0.01f
    var decoderMaxTextLength = 32
    var decoderSampleRate = 44100

    // Speech vocoder and articulation
    var speechSampleRate = 16000
    var speechNMels = 32
    var speechNFft = 512
    var speechHopMs = 10.0f
    var speechWinMs = 25.0f
    var speechFMin = 50.0f
    var speechFMax = 7600.0f
    var speechTopDb = 60.0f
    var speechPreemphasis = 0.97f
    var speechGriffinLimIters = 60
    var speechF0Start = 130.0f
    var speechF0End = 100.0f
    var speechMaxHarmonics = 80
    var speechBurstLevel = 0.12f
    var speechReferenceDir = "dataset/speech"
    var speechPreferRecordings = 0.0f
    var articBandLow = 130
    var articMotorUnits = 5
    var articMuscleFrames = 3
    var articMinLevel = 0.02f
    var speechCepstralCoeffs = 16
    var phonemeBandLow = 300
    var phonemeBandWidth = 44
    var phonemeMinFrames = 1
    var phonemeDecodeWindow = 3
    var phonemeSilenceWeight = 0.08f
    var trainerPhonemeLossWeight = 1.0f
    var larynxBandLow = 290
    var larynxUnits = 10
    var larynxSmoothFrames = 9
    var voiceF0Min = 95.0f
    var voiceF0Max = 255.0f
    var voiceF0Fallback = 165.0f
    var voiceVtlWarp = 0.92f
    var voiceBreathiness = 0.08f
    var voiceSourceRolloff = 1.0f
    var trainerArticLossWeight = 4.0f

    // Multimedia loader
    var loaderVisualTargetW = 32
    var loaderVisualTargetH = 32
    var loaderFovealFieldMultiplier = 2
    var loaderCurriculumMinResolution = 4
    var loaderCurriculumResolutionRamp = 4.0f
    var loaderMaxFrames = 2
    var loaderDummyAudioLength = 500

    // Curriculum
    var curriculumRequiredStableSteps = 100
    var curriculumLossThreshold = 50.0f

    // Trainer / homeostasis
    var trainerBaseLr = 0.0003f
    var trainerMetabolicCostInit = 0.2f
    var trainerPosWeightInit = 30.0f
    var trainerMetabolicActivityHigh = 0.08f
    var trainerMetabolicCostIncrement = 0.1f
    var trainerMetabolicActivityLow = 0.03f
    var trainerMetabolicCostDecrement = 0.05f
    var trainerMetabolicCostMin = 0.1f
    var trainerMetabolicCostMax = 10.0f
    var trainerComaActivityThreshold = 0.0001f
    var trainerComaNoiseLevel = 0.4f
    var trainerFaintActivityThreshold = 0.01f
    var trainerFaintNoiseLevel = 0.15f
    var trainerSeizureActivityThreshold = 0.2f
    var trainerCoolingExponent = -20.0f
    var trainerActiveThreshold = 0.1f
    var trainerNoiseDecayRate = 0.2f
    var trainerStagnationDeltaThreshold = 0.002f
    var trainerStagnationActivityThreshold = 0.05f
    var trainerSeizureResetThreshold = 0.5f
    var trainerVictoryResetThreshold = 0.07f
    var trainerPosWeightVictoryCompare = 30.0f
    var trainerPosWeightVictoryDecrement = 5.0f
    var trainerAdrenalineStagnationCount = 3
    var trainerAdrenalineActivityCeiling = 0.2f
    var trainerAdrenalineLr = 0.001f
    var trainerAdrenalinePosWeightIncrement = 10.0f
    var trainerRewardSuppressionThreshold = 0.8f
    var trainerRewardSuppressionValue = 5.0f
    var trainerAmygdalaTensionMultiplier = 2.0f
    var trainerPosWeightMin = 5.0f
    var trainerPosWeightMax = 100.0f
    var trainerDopamineFloor = 0.25f
    var trainerMetabolicTaxBase = 0.01f
    var trainerMetabolicTaxScale = 0.2f
    var trainerMetabolicCostBioMin = 0.01f
    var trainerMetabolicCostBioMax = 2.0f
    var trainerScaledRewardMultiplier = 10.0f
    var trainerPosWeightBioMin = 1.0f
    var trainerPosWeightBioMax = 50.0f
    var trainerValidationGoodThreshold = 1.05f
    var trainerValidationBadThreshold = 0.8f
    var trainerBackpropLr = 0.0001f
    var trainerVisionDropoutProbability = 0.1f
    var trainerWordMasteryActiveThreshold = 0.05f
    var trainerTextLossWeight = 4.0f
    var trainerVisualLossWeight = 1.0f

    // train.py
    var defaultEpochs = 100
    var datasetDir = "dataset"
    var modelDir = "biological_model"
    var textChunkSize = 6
    var epochsFallback = 1000
    var replayBufferSize = 50
    var reactiveSleepThreshold = 0.25f
    var crankyCounterThreshold = 3
    var foveaScale = 2.0f
    var foveaSmoothing = 0.9f
    var checkpointInterval = 10

    // Validation / testing
    var validationSubdir = "validation"
    var testingSubdir = "testing"
    var validationIntervalEpochs = 1

    // ANN baseline conversion (experimental)
    var useTextModel = ""

    // Dataset downloads
    var minDatasetSizeMb = 0
    var maxDatasetSizeMb = 2048

    // main.py / biogen
    var inferencePacing = 0.01f
    var autoregressCycles = 10
    var autoregressPacing = 0.005f
    var hallucinationFrames = 20
    var hallucinationPacing = 0.005f
    var deepDreamSteps = 300
    var deepDreamStreamInterval = 5
    var deepDreamPacing = 0.002f
    var saccadicCanvasSize = 256
    var saccadicCycles = 15
    var saccadicCenterOffset = 64
    var saccadicPrimingCycles = 3
    var saccadicPacing = 0.005f
    var saccadicBlendOld = 0.3f
    var saccadicBlendNew = 0.7f
    var saccadicMotorScale = 1.5f
    var saccadicMotorOffset = 0.75f
    var foveaClip = 1.0f

    // Dashboard
    var dashboardSecretKey = "biological_secret_key"
    var dashboardHost = "0.0.0.0"
    var dashboardPort = 5005
    var dashboardBrainImage = "diagnostics/web/assets/brain_lateral_view.png"
    var streamServerUrl = "http://127.0.0.1:5005"

    // Real time and real synapses
    var simDtMs = 1.0f
    var nmdaSaturationPerMs = 0.5f
    var ampaTauMs = 2.0f
    var nmdaTauRiseMs = 2.0f
    var nmdaTauDecayMs = 100.0f
    var gabaATauMs = 6.0f
    var gabaADendTauMs = 20.0f
    var gabaBTauRiseMs = 40.0f
    var gabaBTauDecayMs = 150.0f
    var ampaFraction = 0.6f
    var gabaAFraction = 0.85f
    var nmdaMgMm = 1.0f
    var axonVelocityLong = 5.0f
    var axonVelocityLocal = 1.0f
    var synapticDelayMs = 0.5f
    var maxDelayMs = 48.0f
    var delayClasses = 4

    // Cortical microcircuit
    var interneuronRatio = 0.25f
    var mcEeTotal = 3.0f
    var mcEiTotal = 21.4f
    var mcIeTotal = 10.3f
    var mcIiTotal = 0.5f
    var mcFfITotal = 0.9f
    var mcVipITotal = 4.0f
    var mcEBias = 0.078f
    var mcPvBias = 0.021f
    var mcSstBias = 0.016f
    var mcVipBias = 0.016f
    var attVipGain = 0.12f
    var nicotinicVipGain = 1.0f
    var mcFeedbackGain = 0.05f
    var gammaBandLowHz = 20.0f
    var gammaBandHighHz = 100.0f
    var gammaMeasureMinMs = 150.0f
    var gammaMeasureMinPower = 8.0f

    // Dendrites
    var dendTauMs = 7.0f
    var dendGS = 2.81f
    var dendGD = 2.47f
    var dendCBap = 5.35f
    var dendED = 1.6f
    var dendDD = 0.3f
    var dendAWd = -0.535f
    var dendTauWdMs = 30.0f
    var dendBapMs = 2.0f
    var burstIsiMs = 16.0f
    var mcSstTuftGain = 1.0f
    var bdspRate = 0.002f
    var bdspTauPreMs = 20.0f
    var bdspTauAvgMs = 2000.0f
    var bdspPInit = 0.2f

    // Synaptic plasticity
    var plasticityRule = "triplet"
    var plasticityRate = 0.05f
    var plasticityWRef = 0.1f
    var eligibilityTauMs = 1000.0f
    var bcmTargetHz = 5.0f
    var bcmTauMs = 10000.0f
    var earlyLtpTauMs = 5400000.0f
    var tagThreshold = 0.3f
    var prpTauMs = 3600000.0f
    var captureRatePerMs = 1.6666666666666667e-06f
    var prpDaThreshold = 0.3f
    var prpNeThreshold = 0.5f
    var sleepConsolidationHours = 8.0f
    var istdpTauMs = 20.0f
    var istdpTargetHz = 5.0f
    var istdpRate = 0.01f
    var synapticScalingRate = 0.001f

    // Neuromodulation and attention
    var nmHubMeanRate = 0.05f
    var nmSurpriseRate = 0.05f
    var nmSurpriseVarInit = 0.01f
    var nmSurpriseVarFloor = 0.0001f
    var nmExpertCount = 8
    var achBase = 0.3f
    var achUncertaintyGain = 4.0f
    var achListenBonus = 0.2f
    var achRate = 0.2f
    var achAfferentGain = 0.3f
    var achRecurrentSuppression = 0.5f
    var achFeedbackSuppression = 0.5f
    var achAttentionGain = 0.5f
    var achLearningGain = 0.5f
    var achEncodingGain = 0.5f
    var neTonicBase = 0.5f
    var neUtilityGain = 4.0f
    var neTonicRate = 0.1f
    var neUtilityFast = 0.3f
    var neUtilitySlow = 0.02f
    var nePhasicZ = 1.5f
    var nePhasicGain = 1.0f
    var nePhasicDecay = 0.6f
    var neGain = 0.3f
    var neExploreNoise = 1.0f
    var neLearningGain = 0.5f
    var neResetThreshold = 0.5f
    var neResetDepth = 0.7f
    var daValueRate = 0.05f
    var daValueDecay = 0.001f
    var daAlertGain = 0.5f
    var attTopdownGain = 0.5f
    var attSalienceGain = 0.3f
    var attValueGain = 0.3f
    var attNormSigma = 0.05f
    var trnInhibition = 0.4f
    var trnTemperature = 0.1f
    var trnRelevanceRate = 0.1f
    var apicalGain = 0.5f
    var routerTMin = 0.05f
    var routerTMax = 0.5f
    var routerAmplify = 0.5f
    var routerFloor = 0.25f
    var routerUpdateBase = 0.3f
    var routerDaUpdate = 0.5f
    var routerUsageRate = 0.05f
    var routerBalanceRate = 0.01f
    var kdNicotinic = 0.5f
    var kdM1 = 0.5f
    var kdM2 = 0.3f
    var kdA2A = 0.15f
    var kdA1 = 1.0f
    var kdBeta = 0.6f
    var kdD1 = 0.8f
    var kdD2 = 0.2f
    var kd5Ht1A = 0.2f
    var kd5Ht2A = 1.0f
    var neA2AWm = 0.3f
    var neA1Wm = 0.4f
    var d1Stability = 0.4f
    var seroBase = 0.5f
    var seroRewardGain = 1.0f
    var seroRate = 0.05f
    var seroPhasicGain = 1.0f
    var seroPatience = 0.5f
    var seroResetDamp = 0.5f
    var sero2APlasticity = 0.3f
    var seroAversiveGain = 1.0f
    var seroDiscount = 0.5f
    var sero2ADmn = 0.2f
    var nmDtMs = 1.0f
    var thetaHz = 6.0f
    var gammaHz = 40.0f
    var alphaHz = 10.0f
    var thetaDepth = 0.3f
    var gammaDepth = 0.2f
    var ctcGain = 0.3f
    var entrainRate = 0.2f
    var alphaDepth = 0.5f
    var tgDepth = 0.3f
    var salBaseline = 0.5f
    var salEventGain = 0.8f
    var salListen = 0.3f
    var salRise = 0.5f
    var salFall = 0.05f
    var salAfferent = 0.3f
    var salRecurrent = 0.3f
    var salSurprise = 1.0f
    var salAmygdala = 0.5f
    var salNe = 0.5f

    // Thalamus
    var loopSeed = 6
    var lgnBlock = 8
    var mgnBand = 8
    var pulvinarBand = 8
    var trnPerSector = 2
    var trnAttentionDrive = 0.02f
    var tcC = 2.0f
    var tcGL = 0.035f
    var tcEL = -65.0f
    var tcGT = 0.07f
    var tcET = 120.0f
    var tcVH = -60.0f
    var tcVTheta = -35.0f
    var tcVReset = -50.0f
    var tcTauHMinus = 20.0f
    var tcTauHPlus = 100.0f
    var tcGH = 0.0126f
    var tcEH = -40.0f
    var tcVRHalf = -75.0f
    var tcKR = 5.5f
    var tcTauR = 1000.0f
    var tcCaGain = 2.346f
    var tcTauCa = 8472.0f
    var tcCaEntry = 0.04f
    var tcEGabaA = -80.0f
    var tcEGabaB = -95.0f
    var trnC = 2.0f
    var trnGL = 0.035f
    var trnEL = -70.0f
    var trnGT = 0.08f
    var trnET = 120.0f
    var trnVH = -65.0f
    var trnVTheta = -40.0f
    var trnVReset = -50.0f
    var trnTauHMinus = 20.0f
    var trnTauHPlus = 100.0f
    var trnEGabaA = -70.0f
    var thalEAmpa = 0.0f
    var thalAmpaTauMs = 5.0f
    var thalGabaATauMs = 10.0f
    var thalGabaBRiseMs = 30.0f
    var thalGabaBDecayMs = 150.0f
    var thalGabaBKd = 1.0f
    var thalGabaBG = 0.01824f
    var thalBurstH = 0.1f
    var thalDriverWeight = 0.15f
    var thalTcTrn = 0.09284f
    var thalTrnTcA = 0.4412f
    var thalTrnTrn = 0.07395f
    var thalL6Tc = 0.0003f
    var thalL6Trn = 0.0006f
    var thalBgWeight = 0.15f
    var thalAchTc = 0.5905f
    var thalNeTc = 0.6914f
    var thalAchTrn = 0.4244f
    var thalNeTrn = 0.7761f
    var thalNmOffset = -0.02932f

    // Basal ganglia
    var bgPstSalience = 30.0f
    var bgPdDa = 0.15f
    var bgMedDa = 0.9f
    var bgCellsPerChannel = 10
    var bgHeterogeneity = 0.1f
    var bgOffChannel = 0.05f
    var bgBiasMsn = 0.0f
    var bgBiasFsi = 65.5f
    var bgBiasGpe = 90.8f
    var bgBiasStn = 223.3f
    var bgBiasGpi = 504.1f
    var bgDaRef = 0.5f
    var bgD1Gain = 1.0f
    var bgD2Gain = 1.0f
    var bgD2Kd = 0.5f
    var bgBurstCeiling = 2.0f
    var bgTauExcMs = 5.0f
    var bgTauInhMs = 10.0f
    var bgCtxMsn = 1653.4f
    var bgCtxFsi = 104.9f
    var bgCtxStn = 468.9f
    var bgFsiMsn = 63.8f
    var bgMsnMsn = 425.2f
    var bgD2Gpe = 396.7f
    var bgGpeGpe = 132.4f
    var bgGpeStn = 1363.0f
    var bgD1Gpi = 1343.2f
    var bgGpeGpi = 490.0f
    var bgStnGpe = 6000.0f
    var bgStnGpi = 310.1f
    var bgStdpTauMs = 20.0f
    var bgStdpLtd = 0.5f
    var bgLearningRate = 0.05f
    var bgWMax = 1.0f
    var bgSelectFraction = 0.5f

    // Cerebellum
    var cbCognitiveExpansion = 4
    var cbSpeakingThreshold = 0.02f
    var cbErrorGain = 1.0f
    var cbGainMax = 2.0f
    var cbPredScale = 2.0f
    var cbAttenuation = 0.8f
    var cbMdGain = 0.5f
    var cbCogRefHz = 20.0f
    var cbUsDrive = 1.0f
    var cbExpansion = 10
    var cbMfPerGr = 4
    var cbGrPerGo = 50
    var cbPcPerZone = 2
    var cbHeterogeneity = 0.1f
    var cbBiasGo = 14.0f
    var cbBiasMli = 10.0f
    var cbBiasPc = 366.4f
    var cbBiasDcn = 447.7f
    var cbBiasIo = 121.1f
    var cbDcnRestHz = 40.0f
    var cbTauExcMs = 5.0f
    var cbTauInhMs = 10.0f
    var cbTauGolgiMs = 50.0f
    var cbTauSlowMs = 40.0f
    var cbTauNoMs = 50.0f
    var cbEligTauMs = 100.0f
    var cbMfGr = 38.4f
    var cbMfGrSlow = 7.9f
    var cbMfGo = 141.8f
    var cbGrGo = 2106.4f
    var cbGoGr = 3.4f
    var cbGrMli = 1897.2f
    var cbMliPc = 329.9f
    var cbPfPc = 2238.8f
    var cbCfPc = 2000.0f
    var cbPcDcn = 300.0f
    var cbMfDcn = 283.7f
    var cbDcnIo = 24.7f
    var cbErrIo = 60.0f
    var cbWInit = 0.5f
    var cbWMax = 1.0f
    var cbLtd = 0.01f
    var cbLtp = 0.002f

    // Hippocampal formation
    var gridModules = 4
    var gridPerModule = 32
    var gridSpacingM = 0.3f
    var gridPeakHz = 20.0f
    var gridSharpness = 3.0f
    var gridInputGain = 4.0f
    var dgExpansion = 4
    var dgInputs = 20
    var ca3PpInputs = 20
    var ca3MfInputs = 6
    var hpcBasketRatio = 20
    var scBase = 0.05f
    var mfU0 = 0.1f
    var mfFacilitation = 0.25f
    var mfTauFMs = 500.0f
    var hpcStdpTauMs = 20.0f
    var hpcTauExcMs = 5.0f
    var hpcTauInhMs = 10.0f
    var hpcBiasPyr = -10.0f
    var hpcBiasSub = 30.0f
    var hpcBiasBc = 30.0f
    var wPpDg = 60.0f
    var wPpCa3 = 30.0f
    var wMf = 1200.0f
    var wRc = 714.3f
    var wSc = 316.3f
    var wTa = 450.0f
    var wTaGrid = 300.0f
    var ca1GridInputs = 10
    var wCa1Sub = 400.0f
    var wDgBc = 6000.0f
    var wBcDg = 200.0f
    var wCa3Bc = 2431.0f
    var wBcCa3 = 962.2f
    var wCa1Bc = 2685.0f
    var wBcCa1 = 1340.0f
    var thetaInhibition = 200.0f
    var achRecSuppression = 0.8416f
    var achPlasticityGain = 2.0f
    var ca3RcRate = 0.3991f
    var ca3StdpLtd = 0.479f
    var scRate = 0.1397f
    var dgRate = 0.0005f
    var hpcWMax = 1.0f
    var hpcSumMax = 10.67f
    var hpcForgetTauMs = 172800000.0f
    var cortexRate = 0.02f
    var cortexDecay = 0.0005f
    var cortexWMax = 1.0f
    var rippleSeedCells = 10
    var rippleSeedPa = 1430.0f
    var rippleSeedMs = 8
    var rippleMs = 120
    var restEcHz = 0.5f
    var replayStoreRepeats = 15
    var hpcTestOnHz = 40.0f
    var hpcTestOffHz = 1.0f
    var placeWalkSpeed = 0.25f
    var precessionPeakPa = 250.0f
    var cortexRecallGain = 0.5f
    var achNoveltyGain = 0.6f
    var replayEvents = 200
    var replayEventsAwake = 20
    var scNTc = 64
    var scTcPerSector = 8
    var scTrnPerSector = 2
    var scTauRMs = 10.0f
    var scTauAMs = 1000.0f
    var scW = 6.0f
    var scColumns = 6
    var scLongRange = 0.45f
    var scB = 1.13f
    var scAdaptAch = 0.95f
    var scAdaptNe = 0.6f
    var scAdaptMin = 0.05f
    var scI0 = -1.955f
    var scIAch = 0.829f
    var scINe = 1.049f
    var scIHa = 0.3f
    var scIAdo = 0.88f
    var scITc = 0.3f
    var scTcRefHz = 20.0f
    var scNoise = 0.35f
    var scNoiseTauMs = 20.0f
    var scRMaxHz = 20.0f
    var scVDown = -70.0f
    var scVUp = -55.0f
    var scHTauMs = 5.0f
    var scHTauAMs = 80.0f
    var scHW = 6.0f
    var scHB = 2.5f
    var scHI0 = -3.3f
    var scHAch = 1.5f
    var scHEc = 0.6f
    var scHRe = 4.0f
    var scHNoise = 0.3f
    var scSensoryHz = 20.0f
    var scSensorySleepHz = 1.0f
    var scL6TauMs = 20.0f
    var scL6Gain = 4.0f
    var scUpBinMs = 50.0f
    var scUpHz = 2.0f
    var scSpindleBinMs = 250.0f
    var scSpindleFloorHz = 2.0f
    var scSpindleRel = 0.3f
    var scRippleBinMs = 10.0f
    var scRippleFraction = 0.5f
    var scRippleGapMs = 100.0f
    var scSeconds = 20.0f
    var scSwaLoHz = 0.5f
    var scSwaHiHz = 4.5f

    // Amygdala
    var amyCells = 20
    var amyCsRef = 20
    var amyWInit = 0.1f
    var amyWMax = 1.0f
    var amyCtxDensity = 0.15f
    var amyTraceTauMs = 200.0f
    var amyTauExcMs = 5.0f
    var amyTauInhMs = 10.0f
    var amyCsFear = 140.0f
    var amyUsFear = 60.0f
    var amyExtFear = 300.0f
    var amyIlExt = 1500.0f
    var amyFearCel = 600.0f
    var amyOnOff = 300.0f
    var amyFearCem = 600.0f
    var amyOffCem = 300.0f
    var amyItcCem = 1000.0f
    var amyIlItc = 1500.0f
    var amyExtItc = 300.0f
    var amyCsIl = 140.0f
    var amyCtxIl = 30.0f
    var amyBiasBla = 40.0f
    var amyBiasCea = 30.0f
    var amyBiasCelOff = 80.0f
    var amyBiasCem = 60.0f
    var amyBiasIl = 30.0f
    var amyCemExpectation = 30.0f
    var amyIlEligible = 0.3f
    var amyFearRate = 0.05f
    var amyExtRate = 0.002f
    var amyExtTauMs = 864000000.0f
    var amyCemMaxHz = 40.0f
    var amyCsHz = 20.0f
    var amyUsSteps = 50
    var amyUsThreshold = 0.3f
    var amyUsGain = 1.5f
    var amyNeGain = 0.5f

    // Prefrontal and salience networks
    var pfcCells = 20
    var pfcBias = 30.0f
    var ofcRate = 0.1f
    var ofcDrive = 150.0f
    var accConflictDrive = 400.0f
    var accErrorDrive = 200.0f
    var vmpfcDrive = 150.0f
    var vmpfcThreat = 1.0f
    var accMaxHz = 40.0f
    var accTestInhibition = 0.02f
    var accNeGain = 0.5f
    var accStnGain = 0.3f
    var salCells = 20
    var salBiasAi = 30.0f
    var salBiasCen = 40.0f
    var salBiasDmn = 110.0f
    var salEventDrive = 250.0f
    var salTaskDrive = 100.0f
    var salAiCen = 1500.0f
    var salAiInh = 3000.0f
    var salCenInh = 3000.0f
    var salDmnInh = 3000.0f
    var salInhDmn = 300.0f
    var salInhCen = 200.0f
    var salTauInhMs = 20.0f
    var pfcChoiceGain = 10.0f
    var salAcc = 0.5f
    var salTaskRef = 0.05f
    var salEventSteps = 100

    // Retina and visual cortex
    var sensoryResolution = 128
    var retLFraction = 0.6f
    var retLr = 0.63f
    var retMr = 0.31f
    var retAdaptTauMs = 200.0f
    var retAdaptInit = 0.5f
    var retSigma0 = 0.05f
    var retSigmaMc = 0.0f
    var retSigmaMs = 2.0f
    var retParvoTauMs = 15.0f
    var retSigmaPc = 1.0f
    var retSigmaPs = 4.0f
    var retMagnoFastMs = 10.0f
    var retMagnoSlowMs = 60.0f
    var retMagnoSustain = 0.85f
    var retMagnoC50 = 0.02f
    var retGainP = 1500.0f
    var retGainM = 150.0f
    var retTonic = 34.0f
    var v1Stride = 4
    var v1Orientations = 8
    var v1RfSize = 15
    var v1Wavelength = 8.0f
    var v1Sigma = 3.0f
    var v1Aspect = 0.5f
    var v1WLgn = 400.0f
    var v1WLgnInh = 400.0f
    var v1WPushPull = 150.0f
    var v1Tonic = 0.0f
    var v1TonicInh = 0.0f
    var v1TauExcMs = 5.0f
    var v1TauInhMs = 8.0f
    var v1ComplexRadius = 1
    var v1WComplex = 25.0f
    var v1HorizRadius = 3
    var v1HorizSigma = 1.5f
    var v1HorizPower = 4.0f
    var v1WHoriz = 30.0f
    var v1WHorizComplex = 30.0f
    var visTauExcMs = 5.0f
    var visTauInhMs = 8.0f
    var v2PoolRadius = 1
    var v2WPool = 300.0f
    var v2WConj = 200.0f
    var v2WFfi = 20.0f
    var v2Tonic = 0.0f
    var v4Features = 32
    var v4WIn = 300.0f
    var v4WInh = 80.0f
    var v4WEI = 20.0f
    var v4Tonic = 0.0f
    var v4Ffi = 0.8f
    var v4Sigma = 0.002f
    var v4PoolRadius = 0
    var v4LearningRate = 0.2f
    var v4Winners = 2
    var itPoolSites = 8
    var itWIn = 1000.0f
    var itTheta = 0.2f
    var itSigma = 0.02f
    var itInhCells = 20
    var itWInh = 600.0f
    var itWEI = 2.0f
    var itTonic = 0.0f
    var itTraceEta = 0.8f
    var itLearningRate = 0.2f
    var itWinners = 4
    var itMeanRate = 0.05f

    // Dorsal stream and eye movements
    var mtDirections = 8
    var dsDistance = 1
    var dsFastMs = 5.0f
    var dsSlowMs = 30.0f
    var dsRefHz = 100.0f
    var dsPoolRadius = 1
    var dsW = 30.0f
    var dsTonic = 0.0f
    var mtPoolRadius = 2
    var mtW = 60.0f
    var mtWOpponent = 40.0f
    var mtTonic = 0.0f
    var mstW = 3000.0f
    var mstWInh = 2000.0f
    var ppcSurroundSigma = 1.5f
    var ppcSurroundWeight = 1.0f
    var ppcFloor = 4.0f
    var ppcFloorMotion = 10.0f
    var ppcLocalMax = 0.2f
    var ppcGainLum = 1.0f
    var ppcGainOrient = 1.0f
    var ppcGainMotion = 1.0f
    var lipInhCells = 20
    var lipWIn = 400.0f
    var lipPriorityFloor = 0.3f
    var lipLocalSigma = 1.0f
    var lipWLocal = 20.0f
    var lipWInh = 200.0f
    var lipWEI = 2.0f
    var lipWIor = 30.0f
    var lipIorDepth = 1.0f
    var lipTonic = -100.0f
    var fefWLip = 400.0f
    var fefTonic = 0.0f
    var collFixCells = 10
    var collTonic = 0.0f
    var collTauBuildupMs = 50.0f
    var collWFef = 60.0f
    var collWBuildupInh = 20.0f
    var collWBuildupFix = 15.0f
    var collWBuildupBurst = 400.0f
    var collWFixBurst = 400.0f
    var collFixTonic = 90.0f
    var collFixHold = 300.0f
    var collDeadTimeMs = 150.0f
    var collBurstSpikes = 6
    var collIorTauMs = 1500.0f
    var collIorSigma = 1.0f
    var saccadeWindowMs = 300

    // Auditory pathway
    var audChannels = 32
    var audFLo = 100.0f
    var audFHi = 7600.0f
    var audRefDb = 100.0f
    var audKneeDb = 30.0f
    var audCompression = 0.3f
    var audIhcLpHz = 1500.0f
    var audIhcAsym = 0.3f
    var audRmax = 300.0f
    var audHsrSpont = 60.0f
    var audHsrThreshold = 0.15f
    var audLsrSpont = 1.0f
    var audLsrThreshold = 1.5f
    var audRefillMs = 40.0f
    var audDepletion = 0.1f
    var audBushyThreshold = 80.0f
    var audStellateHsr = 0.3f
    var audStellateTauMs = 5.0f
    var audStellateSpread = 0.3f
    var audOctopusTauMs = 1.0f
    var audItdCells = 15
    var audItdRangeUs = 700.0f
    var audMsoMaxCf = 1500.0f
    var audMsoRef = 10000.0f
    var audMsoTauMs = 5.0f
    var audLsoInh = 1.0f
    var audIldCells = 7
    var audIldWidth = 0.25f
    var audAzimuths = 19
    var audSpaceWInit = 0.01f
    var audSpaceLearningRate = 0.2f
    var audSpaceTeachDeg = 10.0f
    var audLevelLo = 20.0f
    var audLevelHi = 150.0f
    var audSpaceWta = 0.98f
    var audHeadRadiusM = 0.0875f
    var audSoundSpeed = 343.0f
    var acCorePerChannel = 5
    var acCoreSigma = 0.6f
    var acSidebandSigma = 2.0f
    var acWIn = 250.0f
    var acWSideband = 30.0f
    var acWCoreSide = 15.0f
    var acTonic = 0.0f
    var acTauExcMs = 10.0f
    var acBeltSites = 16
    var acBeltSpan = 5
    var acFmStep = 2
    var acFmDelayMs = 30.0f
    var acWBeltBand = 30.0f
    var acWBeltFm = 500.0f
    var acBeltTonic = 0.0f
    var acParabelt = 32
    var acWPb = 1000.0f
    var acWPbInh = 100.0f
    var acWPbEI = 2.0f
    var acTauPbMs = 20.0f
    var acPbInhCells = 10
    var acPbLearningRate = 0.2f
    var acPbWinners = 2

    // Audiovisual speech and touch
    var stsPerCategory = 20
    var stsInhCells = 10
    var stsTraceMs = 50.0f
    var stsWidthA = 0.5f
    var stsWidthV = 0.4f
    var stsWA = 150.0f
    var stsWV = 120.0f
    var stsWAv = 600.0f
    var stsWInh = 200.0f
    var stsWEI = 20.0f
    var stsTonic = 0.0f
    var stsLearningRate = 0.2f
    var stsPhonemeGain = 1.0f
    var somaRfSpacing = 1.5f
    var somaPcRfCm = 2.0f
    var somaRampMs = 10.0f
    var somaMuscleStretch = 1.0f
    var somaSaGain = 150.0f
    var somaSaDyn = 2.0f
    var somaRaGain = 4.0f
    var somaPcGain = 0.02f
    var somaPcMax = 300.0f
    var somaIaBase = 40.0f
    var somaIaLen = 60.0f
    var somaIaVel = 20.0f
    var somaIiBase = 40.0f
    var somaIiLen = 60.0f
    var somaIbGain = 100.0f
    var somaTonic = 0.0f
    var somaDcnSurround = 2.0f
    var somaWDcn = 250.0f
    var somaWDcnSur = 20.0f
    var soma3BPool = 1.0f
    var soma3BSurround = 3.0f
    var somaW3B = 1000.0f
    var somaW3BSur = 300.0f
    var somaArea1Pool = 3.0f
    var somaW1 = 600.0f
    var somaW1Ra = 300.0f
    var somaArea2Pool = 6.0f
    var somaW2 = 800.0f
    var somaCortexTonic = 0.0f
    var soma3APerJoint = 24
    var soma3AWidth = 15.0f
    var somaIa3A = 0.0f
    var somaW3A = 150.0f
    var somaBabbleEpochs = 10
    var soma3ALearningRate = 0.1f
    var somaSomWidth = 3.0f
    var somaFeelMs = 100
    var somaSalienceHz = 20.0f
    var somaSalienceGain = 0.5f

    // Speech planning and the streams
    var sensoryFieldDeg = 40.0f
    var langPerItem = 4
    var langJitterPa = 20.0f
    var langSlotMs = 100
    var langSlotGapMs = 20
    var langPlanPa = 200.0f
    var langGradient = 0.92f
    var langNoisePa = 100.0f
    var langNoiseBlockMs = 5
    var langDeletionPa = 300.0f
    var langDeletionTauMs = 900.0f
    var langWChoice = 250.0f
    var langWChoiceInh = 400.0f
    var langWInhDrive = 300.0f
    var langInhCells = 10
    var langSelectMin = 6
    var langSupportPa = 50.0f
    var langMonitorCells = 10
    var langWMonitor = 92.0f
    var langMonitorNoisePa = 30.0f
    var langMonitorMin = 15
    var langTauExcMs = 5.0f
    var langTauInhMs = 10.0f
    var langHearMs = 80
    var langSptPer = 4
    var langWSpt = 120.0f
    var langSptSelf = 180.0f
    var langSptHalfHz = 5.0f
    var langSptTauMs = 100.0f
    var langSptDepression = 1.0f
    var langSptDepressionMs = 2500.0f
    var langSptDepressionHz = 10.0f
    var langSptInh = 2.0f
    var langSptRefHz = 40.0f
    var langAfInit = 0.3f
    var langAfLearningRate = 0.05f
    var langAfGain = 0.5f
    var langAfPlan = 1.0f
    var langMtgPer = 4
    var langWMtg = 160.0f
    var langMtgGateTauMs = 120.0f
    var langMtgGateRef = 0.3f
    var langMtgHold = 40.0f
    var langMtgInh = 10.0f
    var langMtgRefHz = 40.0f
    var langLexPlan = 0.5f
    var langLexSpt = 90.0f
    var langConceptMs = 150
    var langNamePa = 140.0f
    var atlCells = 120
    var atlK = 12
    var atlWIn = 1000.0f
    var atlFfi = 1.0f
    var atlWInh = 300.0f
    var atlInhCells = 12
    var atlWInhDrive = 200.0f
    var atlLearningRate = 0.05f
    var atlHomeostasis = 0.01f
    var atlBiasMax = 0.2f
    var atlReadoutRate = 0.2f
    var atlEpochs = 1000
    var atlRefHz = 40.0f
    var atlPresentMs = 100
    var atlTonic = 0.0f
    var atlConceptGain = 1.0f
    var atlNameGain = 0.4f

    // Speech motor control
    var divaSsmPer = 10
    var divaSsmPa = 400.0f
    var divaM1Units = 5
    var divaSsmRefHz = 40.0f
    var divaRecruitPa = 60.0f
    var divaWFf = 600.0f
    var divaM1Tonic = 0.0f
    var divaMuscleTauMs = 30.0f
    var divaRefHz = 100.0f
    var divaAudDelayMs = 100
    var divaSomDelayMs = 30
    var divaErrPer = 4
    var divaAudSpread = 1.5f
    var divaWErr = 600.0f
    var divaErrDeadzone = 0.04f
    var divaRegionMax = 0.5f
    var divaSuccessError = 0.1f
    var divaErrTonic = 0.0f
    var divaErrRefHz = 100.0f
    var divaErrTauMs = 20.0f
    var divaGAud = 0.6f
    var divaGSom = 1.4f
    var divaFbPa = 300.0f
    var divaFfLearningRate = 1.0f
    var divaBabbleRate = 0.01f
    var divaBabbleTrials = 2000
    var divaTargetRate = 0.2f
    var divaErrorGain = 1.0f

    // Motor control
    var motorActMs = 100
    var motMnPer = 12
    var motMnRecruitPa = 25.0f
    var motIaPer = 4
    var motInPer = 4
    var motRcPer = 4
    var motWIaMn = 150.0f
    var motWIaIn = 100.0f
    var motWInMn = 120.0f
    var motWMnRc = 40.0f
    var motWRcMn = 30.0f
    var motWRcIn = 30.0f
    var motWIb = 40.0f
    var motIaDelayMs = 10
    var motEffDelayMs = 10
    var motCstDelayMs = 10
    var motWCst = 1500.0f
    var motWCstIn = 200.0f
    var motMnTonic = 0.0f
    var motGamma = 0.2f
    var motIaGain = 0.5f
    var motRefHz = 60.0f
    var motMnTauMs = 20.0f
    var motM1TauMs = 20.0f
    var motTauActMs = 15.0f
    var motTauDeactMs = 40.0f
    var motPlantTauMs = 50.0f
    var motMaxSpeed = 10.0f
    var motStiffTauS = 2.0f
    var motCocontraction = 0.25f
    var motProprioDelayMs = 20
    var motJointPer = 4
    var motJointPa = 120.0f
    var motM1Directions = 8
    var motM1Postures = 5
    var motM1Cells = 200
    var motM1Pa = 150.0f
    var motM1BasePa = 160.0f
    var motM1JitterPa = 30.0f
    var motM1PostureWidth = 0.9f
    var motM1RefHz = 60.0f
    var motBabbleTrials = 1000
    var motBabbleMs = 300
    var motBabbleRate = 0.05f
    var motBabbleEpochs = 20
    var motBabbleCommand = 0.15f
    var motBabbleMarginDeg = 3.0f
    var motGoMax = 8.0f
    var motGoTauMs = 150.0f
    var motIntegratorGain = 3.0f
    var motIntegratorMax = 0.5f
    var motIntegratorRange = 0.2f
    var motGoHold = 6.0f
    var motGoPower = 2.0f
    var motReachMs = 800
    var motSeqGradient = 0.8f
    var motSeqPlanPa = 300.0f
    var motSeqNoisePa = 40.0f
    var ocuEbnCells = 20
    var ocuOpnCells = 10
    var ocuEbnPa = 3000.0f
    var ocuEbnErrDeg = 20.0f
    var ocuJitterPa = 20.0f
    var ocuOpnTonicPa = 300.0f
    var ocuOpnPa = 4000.0f
    var ocuTriggerMs = 10.0f
    var ocuLatchHz = 50.0f
    var ocuStopDeg = 0.5f
    var ocuVelPerHz = 1.4f
    var ocuPlantTauMs = 150.0f
    var ocuEbnTauMs = 5.0f
    var ocuHeadFreeDeg = 15.0f
    var ocuHeadShare = 0.6f
    var ocuRangeDeg = 45.0f
    var faceMnPer = 6
    var faceWM1 = 300.0f
    var faceWCma = 300.0f
    var faceUpperIpsi = 1.0f
    var faceLowerIpsi = 0.1f
    var faceRefHz = 60.0f
    var faceTauMs = 40.0f

    // Neuromodulatory nuclei
    var nucCells = 24
    var nucJitterPa = 12.0f
    var nucTauExcMs = 5.0f
    var nucTauInhMs = 10.0f
    var nucPhasicMs = 150
    var nucInterpassS = 1.0f
    var nucSeed = 31
    var nucGabaMs = 50.0f
    var nucSleepH = 8.0f
    var nucWindowMs = 2000
    var nucArousalNoise = 0.3f
    var lcBiasPa = 102.0f
    var lcUtilityPa = 60.0f
    var lcPhasicPa = 140.0f
    var lcOrxPa = 25.0f
    var lcCrfPa = 40.0f
    var lcA2Pa = 70.0f
    var lcA2Pre = 0.7f
    var kdA2Pre = 1.0f
    var kdA2Auto = 0.3f
    var lcVlpoPa = 40.0f
    var lcRefHz = 4.0f
    var neUptakeMs = 300.0f
    var neTonicTauS = 20.0f
    var nePhasicScale = 3.0f
    var vtaChannels = 12
    var vtaPer = 10
    var vtaTauMin = 0.15f
    var vtaTauMax = 0.85f
    var daBiasPa = 100.0f
    var vtaWPa = 220.0f
    var vtaBaseMs = 300
    var vtaResponseMs = 300
    var vtaRpeHz = 24.0f
    var vtaDipHz = 2.2f
    var vtaValueRate = 0.08f
    var vtaCuePa = 120.0f
    var lhbBiasPa = 72.0f
    var lhbAversivePa = 200.0f
    var lhbRmtg = 120.0f
    var rmtgBiasPa = 20.0f
    var rmtgDa = 50.0f
    var daRefHz = 9.0f
    var daUptakeMs = 150.0f
    var daTonicTauS = 20.0f
    var drnBiasPa = 106.0f
    var drnRewardPa = 50.0f
    var drnLhb = 1500.0f
    var drn1APa = 60.0f
    var kd5Ht1AAuto = 0.35f
    var drnOrxPa = 15.0f
    var drnVlpoPa = 40.0f
    var drnRefHz = 3.0f
    var sertUptakeMs = 600.0f
    var seroTonicTauS = 30.0f
    var seroPhasicScale = 3.0f
    var bfBiasPa = 95.0f
    var bfDrivePa = 120.0f
    var bfOrxPa = 20.0f
    var bfA1Pa = 60.0f
    var bfVlpoPa = 40.0f
    var bfRefHz = 10.0f
    var achUptakeMs = 100.0f
    var tmnBiasPa = 47.0f
    var tmnOrxPa = 30.0f
    var tmnVlpoPa = 60.0f
    var tmnRefHz = 4.0f
    var haUptakeMs = 2000.0f
    var haThalamicTc = 0.6f
    var kdH1 = 0.4f
    var orxBiasPa = 85.0f
    var orxArousalPa = 25.0f
    var orxA1Pa = 30.0f
    var orxVlpoPa = 50.0f
    var orxRefHz = 8.0f
    var orxUptakeMs = 3000.0f
    var kdOx = 0.4f
    var vlpoBiasPa = 42.0f
    var vlpoA2APa = 88.0f
    var vlpoWakePa = 108.0f
    var vlpoSleepPa = 80.0f
    var vlpoRefHz = 8.0f
    var orxScnPa = 18.0f
    var vlpoScnPa = 18.0f
    var lcRemPa = 120.0f
    var drnRemPa = 120.0f
    var tmnRemPa = 60.0f
    var bfRemPa = 60.0f

    // Sleep pressure, endocannabinoids and peptides
    var adoRiseH = 18.2f
    var adoDecayH = 4.2f
    var adoActivity = 0.5f
    var kdAdoA1 = 0.5f
    var kdAdoA2A = 0.6f
    var adoPlasticity = 0.4f
    var ecbRelease = 0.02f
    var ecbTauMs = 15000.0f
    var kdCb1 = 0.3f
    var ecbDsi = 0.6f
    var ecbDse = 0.25f
    var opiBase = 0.2f
    var opiRelease = 0.6f
    var opiTauS = 30.0f
    var kdMu = 0.4f
    var opiLiking = 1.0f
    var wantDaGain = 1.0f
    var oxtRelease = 0.5f
    var oxtTauS = 120.0f
    var kdOtr = 0.4f
    var oxtFear = 0.5f
    var oxtSocial = 0.5f
    var avpRelease = 0.4f
    var avpTauS = 120.0f
    var kdV1A = 0.4f
    var avpFear = 0.4f
    var avpActh = 0.6f
    var pvnBiasPa = 55.0f
    var pvnStressPa = 150.0f
    var pvnGrPa = 80.0f
    var pvnRefHz = 30.0f
    var crfTauS = 60.0f
    var acthTauS = 900.0f
    var cortTauS = 1800.0f
    var cortGain = 1.0f
    var adrenalGrowth = 3.0f
    var adrenalTauH = 72.0f
    var kdGr = 0.5f
    var hpaUptake2 = 0.8f
    var rcpDesens = 0.6f
    var rcpDesensTauS = 300.0f
    var rcpRegTauH = 24.0f
    var rcpSet = 0.3f
    var rcpSetpointTauH = 336.0f
    var rcpCalibrateH = 24.0f
    var rcpMax = 2.0f
    var adoPfc = 0.15f
    var hpaScn = 0.06f

    // Sleep: the clock, the REM switch, the sleep circuit and the night
    var sleepSeed = 37
    var sleepStepMin = 2.0f
    var clockTauH = 24.2f
    var clockMu = 0.13f
    var clockQ = 0.3333333333333333f
    var clockK = 0.55f
    var clockAlpha0 = 0.05f
    var clockBeta = 0.03f
    var clockP = 0.5f
    var clockI0 = 9500.0f
    var clockG = 19.875f
    var clockDtH = 0.05f
    var clockDayLux = 1000.0f
    var clockEveningLux = 150.0f
    var clockDawnH = 7.0f
    var clockDuskH = 19.0f
    var clockStartH = 7.0f
    var clockEntrainDays = 30
    var clockEntrainStepH = 0.25f
    var clockDimLux = 10.0f
    var remonBiasPa = 58.0f
    var remonPPa = 80.0f
    var remonClockPa = 20.0f
    var remonMonoPa = 80.0f
    var remonOffPa = 30.0f
    var remonA1Pa = 45.0f
    var remoffBiasPa = 80.0f
    var remoffOrxPa = 40.0f
    var remoffVlpoPa = 10.0f
    var remoffOnPa = 60.0f
    var remoffAdoPa = 10.0f
    var kdVlpoGaba = 0.12f
    var remRefHz = 8.0f
    var remGabaMs = 50.0f
    var pptAch = 0.5f
    var remPRiseMin = 70.0f
    var remPFallMin = 16.0f
    var remPStart = 0.3f
    var n1Min = 4.0f
    var n3Ado = 0.4f
    var n3LatencyMin = 10.0f
    var sleepReplayFraction = 0.05f
    var sleepReplayMax = 200
    var sleepCoupledGain = 0.4f
    var sleepUncoupledGain = 0.04f
    var shyRate = 0.12f
    var shyPrune = 0.01f
    var remDepotRate = 0.35f
    var sleepDeprivationArousal = 0.5f

    // Body: breathing, heart, reflexes, metabolism, hormones and interoception
    var bodySeed = 12
    var bodyDtMs = 5.0f
    var bodySeconds = 60.0f
    var bodyPassMaxS = 10.0f
    var bodyPassMinS = 4.0f
    var respTauMs = 80.0f
    var respTauAMs = 3000.0f
    var respW = 6.0f
    var respB = 8.0f
    var respI0 = -0.3f
    var respCo2 = 0.18f
    var respCo2Ref = 40.0f
    var respArousal = 0.5f
    var respDriveMax = 1.8f
    var respNoise = 0.15f
    var lungTauMs = 350.0f
    var tidalL = 0.5f
    var tidalCo2 = 0.15f
    var co2Prod = 0.1f
    var co2Clear = 0.27f
    var heartIntrinsicBpm = 100.0f
    var heartBeta = 0.5f
    var heartM2 = 0.55f
    var sympCardiacTauMs = 2500.0f
    var vagalTauMs = 300.0f
    var kdBeta1 = 0.4f
    var kdM2Heart = 0.4f
    var strokeMl = 70.0f
    var strokeBeta = 0.35f
    var ejectS = 0.3f
    var wkC = 1.5f
    var wkR0 = 0.72f
    var wkAlpha = 0.4f
    var vasoTauMs = 4000.0f
    var baroP0 = 60.0f
    var baroGain = 0.02f
    var autTauMs = 50.0f
    var ntsW = 4.0f
    var cvlmW = 2.0f
    var rvlmI0 = 0.4f
    var rvlmCvlm = 2.6f
    var rvlmFear = 1.6f
    var rvlmStress = 1.2f
    var rvlmArousal = 1.0f
    var rvlmActivity = 1.6f
    var naActivity = 1.4f
    var rvlmCo2 = 0.03f
    var naI0 = -0.4f
    var naNts = 2.4f
    var inspiredCo2 = 38.0f
    var isoBeta2 = 0.45f
    var naInsp = 1.6f
    var naFear = 1.6f
    var naArousal = 0.8f
    var naSafety = 0.8f
    var sudoTauMs = 1200.0f
    var sudoFear = 2.5f
    var sudoArousal = 1.2f
    var sudoI0 = -2.0f
    var epiTauS = 120.0f
    var epiGain = 0.8f
    var bodyStepS = 60.0f
    var bodyMassKg = 60.0f
    var bmrKcalDay = 1400.0f
    var activityKcalDay = 500.0f
    var bmrSleep = 0.9f
    var gluBasal = 5.0f
    var gluVolL = 12.0f
    var gluBrainMgS = 1.4f
    var gluTissueMgS = 1.6f
    var hgpMgS = 3.0f
    var hgpInsulin = 0.8f
    var hgpGlucagon = 1.2f
    var hgpEpi = 0.8f
    var hgpCort = 0.4f
    var insulinTauS = 600.0f
    var insulinGain = 0.6f
    var glucagonTauS = 600.0f
    var glucagonGain = 0.5f
    var glycogenG = 90.0f
    var gutTauS = 3600.0f
    var absorbTauS = 5400.0f
    var mealKcal = 650.0f
    var mealCarbFrac = 0.5f
    var ghrelinRiseH = 4.0f
    var ghrelinFallH = 0.5f
    var ghrelinCirc = 0.25f
    var leptinPerKg = 0.08f
    var hungerEat = 0.6f
    var satietyGut = 2.0f
    var waterLossLH = 0.09f
    var sweatLH = 0.6f
    var osmPerL = 7.5f
    var osmSet = 287.0f
    var thirstGain = 0.12f
    var thirstDrink = 0.3f
    var drinkL = 0.25f
    var osmAvpGain = 0.1f
    var tempSet = 36.9f
    var tempCirc = 0.35f
    var tempProg = 0.4f
    var tempMel = 0.15f
    var heatCapKjK = 210.0f
    var skinK = 0.0035f
    var skinKDilated = 0.012f
    var ambientC = 28.0f
    var shiverKw = 0.25f
    var shiverGain = 2.0f
    var vasoGain = 3.0f
    var sweatGain = 2.0f
    var tshTauH = 6.0f
    var t3TauD = 2.0f
    var trhCold = 0.15f
    var trhCort = 0.4f
    var t3Bmr = 0.4f
    var t3Heart = 0.15f
    var melTauS = 1800.0f
    var melLuxHalf = 30.0f
    var melVlpoPa = 5.0f
    var folGrowthD = 0.045f
    var folFshMin = 0.35f
    var e2Base = 0.1f
    var e2Fol = 0.9f
    var surgeE2 = 0.75f
    var surgeHoldH = 36.0f
    var surgeH = 24.0f
    var lutealD = 13.0f
    var fshE2 = 0.6f
    var fshP4 = 0.9f
    var fshTauD = 1.0f
    var cycleStartDay = 3.0f
    var carCrf = 0.12f
    var dmhMorning = 3.0f
    var carTauS = 1800.0f
    var carCortBasal = 0.033f
    var kdMr = 0.05f
    var mrPfc = 0.3f
    var grPfc = 0.5f
    var mrHpc = 0.3f
    var grHpc = 0.6f
    var insulaRate = 0.05f
    var insulaVarTau = 20.0f
    var insulaVarFloor = 0.02f
    var insulaZ0 = 2.0f
    var interoSalience = 0.4f
    var interoLc = 0.3f
    var wmJ1 = 8.7f
    var wmJ0 = 1.0f
    var wmTauMs = 20.0f
    var wmDtMs = 2.0f
    var wmBias = -0.2f
    var wmCue = 1.5f
    var wmCueKappa = 4.0f
    var wmCueMs = 250.0f
    var wmNoise = 1.5f
    var wmAlive = 0.1f
    var wmToleranceDeg = 20.0f
    var wmAch = 0.3f
    var avatarSlumpFatigue = 0.6f
    var avatarFlushGain = 1.5f

    // Toggles
    var neuromodEnabled = true
    var textSaccadeEnabled = true
    var akefAutoMerge = false
    var microcircuit = true
    var dendrites = true
    var loops = true
    var memorySystems = true
    var sensorySystems = true
    var languageMotor = true
    var chemistry = true
    var sleep = true

    // Fixed (not settings): every remaining constant in config/constants.py
    val articCalibrationLr = 0.5f
    val articExpectedDuty = 0.5f
    val body = true
    val cerebellumBandHigh = 344
    val cerebellumBandLow = 32
    val ctrlBandHigh = 3
    val ctrlBandLow = 0
    val ctrlEndOfTurn = 0
    val ctrlSpeakerOther = 2
    val ctrlSpeakerSelf = 1
    val cycle = true
    val developmentEnabled = true
    val developmentSeed = 0
    val frameBandLow = 4
    val frameBandWidth = 6
    val genomeKnockouts = ""
    val hippocampusEncodeWhileSpeaking = 0.0f
    val legacyNmDtMs = 1.0f
    val lexicalContextInit = 0.05f
    val mainTimeSteps = 60
    val mcColumnE = 512
    val neuronModel = "adex"
    val phonemeArticulationDrive = 1.6f
    val phonemeArticulationMixMax = 0.75f
    val phonemeArticulationMixStart = 0.15f
    val ratePerStepScale = 1.0f
    val regionalTargetBrocaComposite = 0.17372881355932204f
    val regionalTargetBrocaNeurons = 82.0f
    val speechEnvelopeFloor = 0.1f
    val substeps = 1
    val trainerDeltaLossWeight = 0.0f
    val voiceSilentBandRate = 0.03f
    val voiceTargetRms = 0.14f

    // ── Descriptors ─────────────────────────────────────────────────────────

    val PARAMS: List<Param> = params0() + params1() + params2() + params3() + params4() + params5() + params6() + params7()

    private fun params0(): List<Param> = listOf(
        Param("stdp_learning_rate", "STDP / synaptic plasticity", "Stdp Learning Rate",
            "AetherCortex --stdp-learning-rate (default 0.0001)",
            0.0f, 1.0f, false, { stdpLearningRate }, { stdpLearningRate = it }),
        Param("stdp_decay", "STDP / synaptic plasticity", "Stdp Decay",
            "AetherCortex --stdp-decay (default 1e-05)",
            0.0f, 1.0f, false, { stdpDecay }, { stdpDecay = it }),
        Param("stdp_metabolic_tax", "STDP / synaptic plasticity", "Stdp Metabolic Tax",
            "AetherCortex --stdp-metabolic-tax (default 0.0)",
            0.0f, 1.0f, false, { stdpMetabolicTax }, { stdpMetabolicTax = it }),
        Param("stdp_dopamine_default", "STDP / synaptic plasticity", "Stdp Dopamine Default",
            "AetherCortex --stdp-dopamine-default (default 1.0)",
            0.0f, 10.0f, false, { stdpDopamineDefault }, { stdpDopamineDefault = it }),
        Param("prune_threshold", "STDP / synaptic plasticity", "Prune Threshold",
            "AetherCortex --prune-threshold (default 0.005)",
            0.0f, 1.0f, false, { pruneThreshold }, { pruneThreshold = it }),
        Param("grow_threshold", "STDP / synaptic plasticity", "Grow Threshold",
            "AetherCortex --grow-threshold (default 0.1)",
            0.0f, 1.0f, false, { growThreshold }, { growThreshold = it }),
        Param("permanence_lock", "STDP / synaptic plasticity", "Permanence Lock",
            "AetherCortex --permanence-lock (default 0.2)",
            0.0f, 2.0f, false, { permanenceLock }, { permanenceLock = it }),
        Param("permanence_freeze", "STDP / synaptic plasticity", "Permanence Freeze",
            "AetherCortex --permanence-freeze (default 0.95)",
            0.0f, 9.5f, false, { permanenceFreeze }, { permanenceFreeze = it }),
        Param("hebbian_tag_threshold", "STDP / synaptic plasticity", "Hebbian Tag Threshold",
            "AetherCortex --hebbian-tag-threshold (default 0.5)",
            0.0f, 5.0f, false, { hebbianTagThreshold }, { hebbianTagThreshold = it }),
        Param("hebbian_protect_factor", "STDP / synaptic plasticity", "Hebbian Protect Factor",
            "AetherCortex --hebbian-protect-factor (default 0.1)",
            0.0f, 1.0f, false, { hebbianProtectFactor }, { hebbianProtectFactor = it }),
        Param("metabolic_tax_decay_mult", "STDP / synaptic plasticity", "Metabolic Tax Decay Mult",
            "AetherCortex --metabolic-tax-decay-mult (default 0.005)",
            0.0f, 1.0f, false, { metabolicTaxDecayMult }, { metabolicTaxDecayMult = it }),
        Param("myelin_dopamine_threshold", "STDP / synaptic plasticity", "Myelin Dopamine Threshold",
            "AetherCortex --myelin-dopamine-threshold (default 1.5)",
            0.0f, 15.0f, false, { myelinDopamineThreshold }, { myelinDopamineThreshold = it }),
        Param("myelin_growth_rate_dense", "STDP / synaptic plasticity", "Myelin Growth Rate Dense",
            "AetherCortex --myelin-growth-rate-dense (default 0.25)",
            0.0f, 2.5f, false, { myelinGrowthRateDense }, { myelinGrowthRateDense = it }),
        Param("myelin_growth_rate_conv", "STDP / synaptic plasticity", "Myelin Growth Rate Conv",
            "AetherCortex --myelin-growth-rate-conv (default 0.05)",
            0.0f, 1.0f, false, { myelinGrowthRateConv }, { myelinGrowthRateConv = it }),
        Param("myelin_growth_rate_recurrent", "STDP / synaptic plasticity", "Myelin Growth Rate Recurrent",
            "AetherCortex --myelin-growth-rate-recurrent (default 0.05)",
            0.0f, 1.0f, false, { myelinGrowthRateRecurrent }, { myelinGrowthRateRecurrent = it }),
        Param("forget_dopamine_threshold", "STDP / synaptic plasticity", "Forget Dopamine Threshold",
            "AetherCortex --forget-dopamine-threshold (default 0.5)",
            0.0f, 5.0f, false, { forgetDopamineThreshold }, { forgetDopamineThreshold = it }),
        Param("forget_rate_dense", "STDP / synaptic plasticity", "Forget Rate Dense",
            "AetherCortex --forget-rate-dense (default 0.002)",
            0.0f, 1.0f, false, { forgetRateDense }, { forgetRateDense = it }),
        Param("forget_rate_conv", "STDP / synaptic plasticity", "Forget Rate Conv",
            "AetherCortex --forget-rate-conv (default 0.001)",
            0.0f, 1.0f, false, { forgetRateConv }, { forgetRateConv = it }),
        Param("forget_rate_recurrent", "STDP / synaptic plasticity", "Forget Rate Recurrent",
            "AetherCortex --forget-rate-recurrent (default 0.001)",
            0.0f, 1.0f, false, { forgetRateRecurrent }, { forgetRateRecurrent = it }),
        Param("homeostatic_weight_budget_dense", "STDP / synaptic plasticity", "Homeostatic Weight Budget Dense",
            "AetherCortex --homeostatic-weight-budget-dense (default 30.0)",
            0.0f, 300.0f, false, { homeostaticWeightBudgetDense }, { homeostaticWeightBudgetDense = it }),
        Param("homeostatic_weight_budget_conv", "STDP / synaptic plasticity", "Homeostatic Weight Budget Conv",
            "AetherCortex --homeostatic-weight-budget-conv (default 15.0)",
            0.0f, 150.0f, false, { homeostaticWeightBudgetConv }, { homeostaticWeightBudgetConv = it }),
        Param("facilitation_u_decay_dense", "Facilitation", "Facilitation U Decay Dense",
            "AetherCortex --facilitation-u-decay-dense (default 0.9)",
            0.0f, 9.0f, false, { facilitationUDecayDense }, { facilitationUDecayDense = it }),
        Param("facilitation_u_decay_conv", "Facilitation", "Facilitation U Decay Conv",
            "AetherCortex --facilitation-u-decay-conv (default 0.95)",
            0.0f, 9.5f, false, { facilitationUDecayConv }, { facilitationUDecayConv = it }),
        Param("facilitation_x_recovery", "Facilitation", "Facilitation X Recovery",
            "AetherCortex --facilitation-x-recovery (default 0.98)",
            0.0f, 9.8f, false, { facilitationXRecovery }, { facilitationXRecovery = it }),
        Param("facilitation_u_increment", "Facilitation", "Facilitation U Increment",
            "AetherCortex --facilitation-u-increment (default 0.3)",
            0.0f, 3.0f, false, { facilitationUIncrement }, { facilitationUIncrement = it }),
        Param("facilitation_dynamic_gain", "Facilitation", "Facilitation Dynamic Gain",
            "AetherCortex --facilitation-dynamic-gain (default 2.0)",
            0.0f, 20.0f, false, { facilitationDynamicGain }, { facilitationDynamicGain = it }),
        Param("dense_reset_multiplier", "Dense/LIF membrane dynamics", "Dense Reset Multiplier",
            "AetherCortex --dense-reset-multiplier (default 2.0)",
            0.0f, 20.0f, false, { denseResetMultiplier }, { denseResetMultiplier = it }),
        Param("dense_threshold_jump", "Dense/LIF membrane dynamics", "Dense Threshold Jump",
            "AetherCortex --dense-threshold-jump (default 0.5)",
            0.0f, 5.0f, false, { denseThresholdJump }, { denseThresholdJump = it }),
        Param("dense_threshold_decay", "Dense/LIF membrane dynamics", "Dense Threshold Decay",
            "AetherCortex --dense-threshold-decay (default 0.9)",
            0.0f, 9.0f, false, { denseThresholdDecay }, { denseThresholdDecay = it }),
        Param("dense_lateral_inhibition", "Dense/LIF membrane dynamics", "Dense Lateral Inhibition",
            "AetherCortex --dense-lateral-inhibition (default 0.55)",
            0.0f, 5.5f, false, { denseLateralInhibition }, { denseLateralInhibition = it }),
        Param("dense_membrane_clip", "Dense/LIF membrane dynamics", "Dense Membrane Clip",
            "AetherCortex --dense-membrane-clip (default 10.0)",
            0.0f, 100.0f, false, { denseMembraneClip }, { denseMembraneClip = it }),
        Param("dense_habituation_blend", "Dense/LIF membrane dynamics", "Dense Habituation Blend",
            "AetherCortex --dense-habituation-blend (default 0.9)",
            0.0f, 9.0f, false, { denseHabituationBlend }, { denseHabituationBlend = it }),
        Param("dense_habituation_decay", "Dense/LIF membrane dynamics", "Dense Habituation Decay",
            "AetherCortex --dense-habituation-decay (default 0.1)",
            0.0f, 1.0f, false, { denseHabituationDecay }, { denseHabituationDecay = it }),
        Param("dense_dark_input_skip", "Dense/LIF membrane dynamics", "Dense Dark Input Skip",
            "AetherCortex --dense-dark-input-skip (default 0.0001)",
            0.0f, 1.0f, false, { denseDarkInputSkip }, { denseDarkInputSkip = it }),
        Param("dense_habituation_gain_default", "Dense/LIF membrane dynamics", "Dense Habituation Gain Default",
            "AetherCortex --dense-habituation-gain-default (default 0.85)",
            0.0f, 8.5f, false, { denseHabituationGainDefault }, { denseHabituationGainDefault = it }),
        Param("conv_habituation_gain_default", "Conv membrane dynamics", "Conv Habituation Gain Default",
            "AetherCortex --conv-habituation-gain-default (default 0.4)",
            0.0f, 4.0f, false, { convHabituationGainDefault }, { convHabituationGainDefault = it }),
        Param("conv_blur_kernel", "Conv membrane dynamics", "Conv Blur Kernel",
            "AetherCortex --conv-blur-kernel (default 3)",
            0.0f, 30.0f, true, { convBlurKernel.toFloat() }, { convBlurKernel = it.toInt() }),
        Param("conv_blur_weight", "Conv membrane dynamics", "Conv Blur Weight",
            "AetherCortex --conv-blur-weight (default 0.25)",
            0.0f, 2.5f, false, { convBlurWeight }, { convBlurWeight = it }),
        Param("conv_reset_multiplier", "Conv membrane dynamics", "Conv Reset Multiplier",
            "AetherCortex --conv-reset-multiplier (default 2.0)",
            0.0f, 20.0f, false, { convResetMultiplier }, { convResetMultiplier = it }),
        Param("conv_threshold_jump", "Conv membrane dynamics", "Conv Threshold Jump",
            "AetherCortex --conv-threshold-jump (default 0.5)",
            0.0f, 5.0f, false, { convThresholdJump }, { convThresholdJump = it }),
        Param("conv_threshold_decay", "Conv membrane dynamics", "Conv Threshold Decay",
            "AetherCortex --conv-threshold-decay (default 0.9)",
            0.0f, 9.0f, false, { convThresholdDecay }, { convThresholdDecay = it }),
        Param("conv_habituation_noise", "Conv membrane dynamics", "Conv Habituation Noise",
            "AetherCortex --conv-habituation-noise (default 0.001)",
            0.0f, 1.0f, false, { convHabituationNoise }, { convHabituationNoise = it }),
        Param("conv_habituation_blend", "Conv membrane dynamics", "Conv Habituation Blend",
            "AetherCortex --conv-habituation-blend (default 0.999)",
            0.0f, 9.99f, false, { convHabituationBlend }, { convHabituationBlend = it }),
        Param("conv_habituation_decay", "Conv membrane dynamics", "Conv Habituation Decay",
            "AetherCortex --conv-habituation-decay (default 0.001)",
            0.0f, 1.0f, false, { convHabituationDecay }, { convHabituationDecay = it }),
        Param("recurrent_habituation_gain_default", "Recurrent membrane dynamics", "Recurrent Habituation Gain Default",
            "AetherCortex --recurrent-habituation-gain-default (default 0.85)",
            0.0f, 8.5f, false, { recurrentHabituationGainDefault }, { recurrentHabituationGainDefault = it }),
        Param("recurrent_lateral_inhibition", "Recurrent membrane dynamics", "Recurrent Lateral Inhibition",
            "AetherCortex --recurrent-lateral-inhibition (default 0.25)",
            0.0f, 2.5f, false, { recurrentLateralInhibition }, { recurrentLateralInhibition = it }),
        Param("recurrent_reset_multiplier", "Recurrent membrane dynamics", "Recurrent Reset Multiplier",
            "AetherCortex --recurrent-reset-multiplier (default 3.5)",
            0.0f, 35.0f, false, { recurrentResetMultiplier }, { recurrentResetMultiplier = it }),
        Param("recurrent_threshold_jump", "Recurrent membrane dynamics", "Recurrent Threshold Jump",
            "AetherCortex --recurrent-threshold-jump (default 1.2)",
            0.0f, 12.0f, false, { recurrentThresholdJump }, { recurrentThresholdJump = it }),
        Param("recurrent_threshold_decay", "Recurrent membrane dynamics", "Recurrent Threshold Decay",
            "AetherCortex --recurrent-threshold-decay (default 0.9)",
            0.0f, 9.0f, false, { recurrentThresholdDecay }, { recurrentThresholdDecay = it }),
        Param("recurrent_habituation_blend", "Recurrent membrane dynamics", "Recurrent Habituation Blend",
            "AetherCortex --recurrent-habituation-blend (default 0.9)",
            0.0f, 9.0f, false, { recurrentHabituationBlend }, { recurrentHabituationBlend = it }),
        Param("recurrent_habituation_decay", "Recurrent membrane dynamics", "Recurrent Habituation Decay",
            "AetherCortex --recurrent-habituation-decay (default 0.1)",
            0.0f, 1.0f, false, { recurrentHabituationDecay }, { recurrentHabituationDecay = it }),
        Param("deconv_habituation_gain_default", "Deconv membrane dynamics", "Deconv Habituation Gain Default",
            "AetherCortex --deconv-habituation-gain-default (default 0.85)",
            0.0f, 8.5f, false, { deconvHabituationGainDefault }, { deconvHabituationGainDefault = it }),
        Param("deconv_blur_kernel", "Deconv membrane dynamics", "Deconv Blur Kernel",
            "AetherCortex --deconv-blur-kernel (default 3)",
            0.0f, 30.0f, true, { deconvBlurKernel.toFloat() }, { deconvBlurKernel = it.toInt() }),
        Param("deconv_blur_weight", "Deconv membrane dynamics", "Deconv Blur Weight",
            "AetherCortex --deconv-blur-weight (default 0.25)",
            0.0f, 2.5f, false, { deconvBlurWeight }, { deconvBlurWeight = it }),
        Param("deconv_reset_multiplier", "Deconv membrane dynamics", "Deconv Reset Multiplier",
            "AetherCortex --deconv-reset-multiplier (default 3.5)",
            0.0f, 35.0f, false, { deconvResetMultiplier }, { deconvResetMultiplier = it }),
        Param("deconv_threshold_jump", "Deconv membrane dynamics", "Deconv Threshold Jump",
            "AetherCortex --deconv-threshold-jump (default 1.2)",
            0.0f, 12.0f, false, { deconvThresholdJump }, { deconvThresholdJump = it }),
        Param("deconv_threshold_decay", "Deconv membrane dynamics", "Deconv Threshold Decay",
            "AetherCortex --deconv-threshold-decay (default 0.9)",
            0.0f, 9.0f, false, { deconvThresholdDecay }, { deconvThresholdDecay = it }),
        Param("subcortex_habituation_gain_default", "SubCortexNetwork", "Subcortex Habituation Gain Default",
            "AetherCortex --subcortex-habituation-gain-default (default 0.85)",
            0.0f, 8.5f, false, { subcortexHabituationGainDefault }, { subcortexHabituationGainDefault = it }),
        Param("hippocampus_beta", "Hippocampus", "Hippocampus Beta",
            "AetherCortex --hippocampus-beta (default 0.8)",
            0.0f, 8.0f, false, { hippocampusBeta }, { hippocampusBeta = it }),
        Param("hippocampus_threshold", "Hippocampus", "Hippocampus Threshold",
            "AetherCortex --hippocampus-threshold (default 0.25)",
            0.0f, 2.5f, false, { hippocampusThreshold }, { hippocampusThreshold = it }),
        Param("hippocampus_noise_std", "Hippocampus", "Hippocampus Noise Std",
            "AetherCortex --hippocampus-noise-std (default 0.1)",
            0.0f, 1.0f, false, { hippocampusNoiseStd }, { hippocampusNoiseStd = it }),
        Param("hippocampus_reset_multiplier", "Hippocampus", "Hippocampus Reset Multiplier",
            "AetherCortex --hippocampus-reset-multiplier (default 3.5)",
            0.0f, 35.0f, false, { hippocampusResetMultiplier }, { hippocampusResetMultiplier = it }),
        Param("hippocampus_fatigue_increment", "Hippocampus", "Hippocampus Fatigue Increment",
            "AetherCortex --hippocampus-fatigue-increment (default 3.0)",
            0.0f, 30.0f, false, { hippocampusFatigueIncrement }, { hippocampusFatigueIncrement = it }),
        Param("hippocampus_threshold_decay", "Hippocampus", "Hippocampus Threshold Decay",
            "AetherCortex --hippocampus-threshold-decay (default 0.95)",
            0.0f, 9.5f, false, { hippocampusThresholdDecay }, { hippocampusThresholdDecay = it }),
        Param("hippocampus_fastweight_blend", "Hippocampus", "Hippocampus Fastweight Blend",
            "AetherCortex --hippocampus-fastweight-blend (default 0.99)",
            0.0f, 9.9f, false, { hippocampusFastweightBlend }, { hippocampusFastweightBlend = it }),
        Param("hippocampus_fastweight_rate", "Hippocampus", "Hippocampus Fastweight Rate",
            "AetherCortex --hippocampus-fastweight-rate (default 0.01)",
            0.0f, 1.0f, false, { hippocampusFastweightRate }, { hippocampusFastweightRate = it }),
        Param("basal_ganglia_threshold", "Basal ganglia", "Basal Ganglia Threshold",
            "AetherCortex --basal-ganglia-threshold (default 1.0)",
            0.0f, 10.0f, false, { basalGangliaThreshold }, { basalGangliaThreshold = it }),
        Param("basal_ganglia_gate_threshold_init", "Basal ganglia", "Basal Ganglia Gate Threshold Init",
            "AetherCortex --basal-ganglia-gate-threshold-init (default 0.1)",
            0.0f, 1.0f, false, { basalGangliaGateThresholdInit }, { basalGangliaGateThresholdInit = it }),
        Param("basal_ganglia_reset_multiplier", "Basal ganglia", "Basal Ganglia Reset Multiplier",
            "AetherCortex --basal-ganglia-reset-multiplier (default 5.0)",
            0.0f, 50.0f, false, { basalGangliaResetMultiplier }, { basalGangliaResetMultiplier = it }),
        Param("basal_ganglia_threshold_jump", "Basal ganglia", "Basal Ganglia Threshold Jump",
            "AetherCortex --basal-ganglia-threshold-jump (default 2.0)",
            0.0f, 20.0f, false, { basalGangliaThresholdJump }, { basalGangliaThresholdJump = it }),
        Param("basal_ganglia_threshold_decay", "Basal ganglia", "Basal Ganglia Threshold Decay",
            "AetherCortex --basal-ganglia-threshold-decay (default 0.9)",
            0.0f, 9.0f, false, { basalGangliaThresholdDecay }, { basalGangliaThresholdDecay = it }),
        Param("amygdala_threshold", "Amygdala", "Amygdala Threshold",
            "AetherCortex --amygdala-threshold (default 1.0)",
            0.0f, 10.0f, false, { amygdalaThreshold }, { amygdalaThreshold = it }),
        Param("amygdala_beta", "Amygdala", "Amygdala Beta",
            "AetherCortex --amygdala-beta (default 0.5)",
            0.0f, 5.0f, false, { amygdalaBeta }, { amygdalaBeta = it }),
        Param("amygdala_saliency_init", "Amygdala", "Amygdala Saliency Init",
            "AetherCortex --amygdala-saliency-init (default 0.05)",
            0.0f, 1.0f, false, { amygdalaSaliencyInit }, { amygdalaSaliencyInit = it }),
        Param("amygdala_baseline_fear", "Amygdala", "Amygdala Baseline Fear",
            "AetherCortex --amygdala-baseline-fear (default 0.05)",
            0.0f, 1.0f, false, { amygdalaBaselineFear }, { amygdalaBaselineFear = it }),
        Param("amygdala_saliency_blend", "Amygdala", "Amygdala Saliency Blend",
            "AetherCortex --amygdala-saliency-blend (default 0.9)",
            0.0f, 9.0f, false, { amygdalaSaliencyBlend }, { amygdalaSaliencyBlend = it }),
        Param("amygdala_reset_multiplier", "Amygdala", "Amygdala Reset Multiplier",
            "AetherCortex --amygdala-reset-multiplier (default 2.0)",
            0.0f, 20.0f, false, { amygdalaResetMultiplier }, { amygdalaResetMultiplier = it }),
        Param("amygdala_fear_blend", "Amygdala", "Amygdala Fear Blend",
            "AetherCortex --amygdala-fear-blend (default 0.95)",
            0.0f, 9.5f, false, { amygdalaFearBlend }, { amygdalaFearBlend = it }),
        Param("cerebellum_threshold", "Cerebellum", "Cerebellum Threshold",
            "AetherCortex --cerebellum-threshold (default 0.1)",
            0.0f, 1.0f, false, { cerebellumThreshold }, { cerebellumThreshold = it }),
        Param("cerebellum_beta", "Cerebellum", "Cerebellum Beta",
            "AetherCortex --cerebellum-beta (default 0.99)",
            0.0f, 9.9f, false, { cerebellumBeta }, { cerebellumBeta = it }),
        Param("cerebellum_reset_multiplier", "Cerebellum", "Cerebellum Reset Multiplier",
            "AetherCortex --cerebellum-reset-multiplier (default 0.8)",
            0.0f, 8.0f, false, { cerebellumResetMultiplier }, { cerebellumResetMultiplier = it }),
        Param("cerebellum_threshold_jump", "Cerebellum", "Cerebellum Threshold Jump",
            "AetherCortex --cerebellum-threshold-jump (default 0.1)",
            0.0f, 1.0f, false, { cerebellumThresholdJump }, { cerebellumThresholdJump = it }),
        Param("cerebellum_threshold_decay", "Cerebellum", "Cerebellum Threshold Decay",
            "AetherCortex --cerebellum-threshold-decay (default 0.9)",
            0.0f, 9.0f, false, { cerebellumThresholdDecay }, { cerebellumThresholdDecay = it }),
        Param("surrogate_gamma", "Surrogate gradient", "Surrogate Gamma",
            "AetherCortex --surrogate-gamma (default 2.0)",
            0.0f, 20.0f, false, { surrogateGamma }, { surrogateGamma = it }),
        Param("connectome_threshold", "Connectome", "Connectome Threshold",
            "AetherCortex --connectome-threshold (default 0.05)",
            0.0f, 1.0f, false, { connectomeThreshold }, { connectomeThreshold = it }),
        Param("broca_wta_k", "Connectome", "Broca Wta K",
            "AetherCortex --broca-wta-k (default 2)",
            0.0f, 20.0f, true, { brocaWtaK.toFloat() }, { brocaWtaK = it.toInt() }),
        Param("broca_threshold_decay", "Connectome", "Broca Threshold Decay",
            "AetherCortex --broca-threshold-decay (default 0.45)",
            0.0f, 4.5f, false, { brocaThresholdDecay }, { brocaThresholdDecay = it }),
        Param("lexical_self_inhibition", "Connectome", "Lexical Self Inhibition",
            "AetherCortex --lexical-self-inhibition (default 2.5)",
            0.0f, 25.0f, false, { lexicalSelfInhibition }, { lexicalSelfInhibition = it }),
        Param("lexical_trace_decay", "Connectome", "Lexical Trace Decay",
            "AetherCortex --lexical-trace-decay (default 0.35)",
            0.0f, 3.5f, false, { lexicalTraceDecay }, { lexicalTraceDecay = it }),
        Param("temporal_persistence", "Connectome", "Temporal Persistence",
            "AetherCortex --temporal-persistence (default 0.1)",
            0.0f, 1.0f, false, { temporalPersistence }, { temporalPersistence = it }),
        Param("vwfa_threshold", "Connectome", "Vwfa Threshold",
            "AetherCortex --vwfa-threshold (default 0.2)",
            0.0f, 2.0f, false, { vwfaThreshold }, { vwfaThreshold = it }),
        Param("vwfa_persistence", "Connectome", "Vwfa Persistence",
            "AetherCortex --vwfa-persistence (default 0.1)",
            0.0f, 1.0f, false, { vwfaPersistence }, { vwfaPersistence = it }),
        Param("connectome_hippocampus_threshold", "Connectome", "Connectome Hippocampus Threshold",
            "AetherCortex --connectome-hippocampus-threshold (default 0.1)",
            0.0f, 1.0f, false, { connectomeHippocampusThreshold }, { connectomeHippocampusThreshold = it }),
        Param("prefrontal_threshold", "Connectome", "Prefrontal Threshold",
            "AetherCortex --prefrontal-threshold (default 0.05)",
            0.0f, 1.0f, false, { prefrontalThreshold }, { prefrontalThreshold = it }),
        Param("connectome_basal_ganglia_threshold", "Connectome", "Connectome Basal Ganglia Threshold",
            "AetherCortex --connectome-basal-ganglia-threshold (default 0.2)",
            0.0f, 2.0f, false, { connectomeBasalGangliaThreshold }, { connectomeBasalGangliaThreshold = it }),
        Param("frontal_language_threshold", "Connectome", "Frontal Language Threshold",
            "AetherCortex --frontal-language-threshold (default 0.05)",
            0.0f, 1.0f, false, { frontalLanguageThreshold }, { frontalLanguageThreshold = it }),
        Param("frontal_language_persistence", "Connectome", "Frontal Language Persistence",
            "AetherCortex --frontal-language-persistence (default 0.1)",
            0.0f, 1.0f, false, { frontalLanguagePersistence }, { frontalLanguagePersistence = it }),
        Param("dopamine_init", "Connectome", "Dopamine Init",
            "AetherCortex --dopamine-init (default 1.0)",
            0.0f, 10.0f, false, { dopamineInit }, { dopamineInit = it }),
        Param("pupil_init", "Connectome", "Pupil Init",
            "AetherCortex --pupil-init (default 0.5)",
            0.0f, 5.0f, false, { pupilInit }, { pupilInit = it }),
        Param("pupil_min", "Connectome", "Pupil Min",
            "AetherCortex --pupil-min (default 0.05)",
            0.0f, 1.0f, false, { pupilMin }, { pupilMin = it }),
        Param("pupil_max", "Connectome", "Pupil Max",
            "AetherCortex --pupil-max (default 0.65)",
            0.0f, 6.5f, false, { pupilMax }, { pupilMax = it }),
        Param("pupil_contract_trigger", "Connectome", "Pupil Contract Trigger",
            "AetherCortex --pupil-contract-trigger (default 0.1)",
            0.0f, 1.0f, false, { pupilContractTrigger }, { pupilContractTrigger = it }),
        Param("pupil_contract_step", "Connectome", "Pupil Contract Step",
            "AetherCortex --pupil-contract-step (default 0.08)",
            0.0f, 1.0f, false, { pupilContractStep }, { pupilContractStep = it }),
        Param("pupil_dilate_trigger", "Connectome", "Pupil Dilate Trigger",
            "AetherCortex --pupil-dilate-trigger (default 0.02)",
            0.0f, 1.0f, false, { pupilDilateTrigger }, { pupilDilateTrigger = it }),
        Param("pupil_dilate_step", "Connectome", "Pupil Dilate Step",
            "AetherCortex --pupil-dilate-step (default 0.05)",
            0.0f, 1.0f, false, { pupilDilateStep }, { pupilDilateStep = it }),
        Param("pfc_feedback_gain", "Connectome", "Pfc Feedback Gain",
            "AetherCortex --pfc-feedback-gain (default 0.05)",
            0.0f, 1.0f, false, { pfcFeedbackGain }, { pfcFeedbackGain = it }),
        Param("broca_feedback_gain", "Connectome", "Broca Feedback Gain",
            "AetherCortex --broca-feedback-gain (default 0.5)",
            0.0f, 5.0f, false, { brocaFeedbackGain }, { brocaFeedbackGain = it }),
        Param("internal_voice_mix", "Connectome", "Internal Voice Mix",
            "AetherCortex --internal-voice-mix (default 0.1)",
            0.0f, 1.0f, false, { internalVoiceMix }, { internalVoiceMix = it }),
        Param("basal_ganglia_overdrive", "Connectome", "Basal Ganglia Overdrive",
            "AetherCortex --basal-ganglia-overdrive (default 1.5)",
            0.0f, 15.0f, false, { basalGangliaOverdrive }, { basalGangliaOverdrive = it }),
        Param("regional_target_visual", "Connectome", "Regional Target Visual",
            "AetherCortex --regional-target-visual (default 0.1)",
            0.0f, 1.0f, false, { regionalTargetVisual }, { regionalTargetVisual = it }),
        Param("regional_target_temporal", "Connectome", "Regional Target Temporal",
            "AetherCortex --regional-target-temporal (default 0.08)",
            0.0f, 1.0f, false, { regionalTargetTemporal }, { regionalTargetTemporal = it }),
        Param("regional_target_parietal", "Connectome", "Regional Target Parietal",
            "AetherCortex --regional-target-parietal (default 0.08)",
            0.0f, 1.0f, false, { regionalTargetParietal }, { regionalTargetParietal = it }),
        Param("regional_target_executive", "Connectome", "Regional Target Executive",
            "AetherCortex --regional-target-executive (default 0.05)",
            0.0f, 1.0f, false, { regionalTargetExecutive }, { regionalTargetExecutive = it }),
        Param("regional_target_broca", "Connectome", "Regional Target Broca",
            "AetherCortex --regional-target-broca (default 0.05)",
            0.0f, 1.0f, false, { regionalTargetBroca }, { regionalTargetBroca = it }),
        Param("regional_target_hippocampus", "Connectome", "Regional Target Hippocampus",
            "AetherCortex --regional-target-hippocampus (default 0.15)",
            0.0f, 1.5f, false, { regionalTargetHippocampus }, { regionalTargetHippocampus = it }),
        Param("regional_target_motor_strip", "Connectome", "Regional Target Motor Strip",
            "AetherCortex --regional-target-motor-strip (default 0.1)",
            0.0f, 1.0f, false, { regionalTargetMotorStrip }, { regionalTargetMotorStrip = it }),
        Param("regional_target_fallback", "Connectome", "Regional Target Fallback",
            "AetherCortex --regional-target-fallback (default 0.08)",
            0.0f, 1.0f, false, { regionalTargetFallback }, { regionalTargetFallback = it }),
        Param("homeostatic_drift_rate", "Connectome", "Homeostatic Drift Rate",
            "AetherCortex --homeostatic-drift-rate (default 0.02)",
            0.0f, 1.0f, false, { homeostaticDriftRate }, { homeostaticDriftRate = it }),
        Param("homeostatic_drift_clip", "Connectome", "Homeostatic Drift Clip",
            "AetherCortex --homeostatic-drift-clip (default 0.05)",
            0.0f, 1.0f, false, { homeostaticDriftClip }, { homeostaticDriftClip = it }),
        Param("regional_threshold_floor", "Connectome", "Regional Threshold Floor",
            "AetherCortex --regional-threshold-floor (default 0.01)",
            0.0f, 1.0f, false, { regionalThresholdFloor }, { regionalThresholdFloor = it }),
        Param("regional_threshold_ceiling", "Connectome", "Regional Threshold Ceiling",
            "AetherCortex --regional-threshold-ceiling (default 3.0)",
            0.0f, 30.0f, false, { regionalThresholdCeiling }, { regionalThresholdCeiling = it }),
        Param("gating_decay_rate", "Connectome", "Gating Decay Rate",
            "AetherCortex --gating-decay-rate (default -10.0)",
            -100.0f, 1.0f, false, { gatingDecayRate }, { gatingDecayRate = it }),
        Param("gating_activity_baseline", "Connectome", "Gating Activity Baseline",
            "AetherCortex --gating-activity-baseline (default 0.15)",
            0.0f, 1.5f, false, { gatingActivityBaseline }, { gatingActivityBaseline = it }),
        Param("tokenizer_visual_dim", "Tokenizer", "Tokenizer Visual Dim",
            "AetherCortex --tokenizer-visual-dim (default 1024)",
            0.0f, 10240.0f, true, { tokenizerVisualDim.toFloat() }, { tokenizerVisualDim = it.toInt() }),
        Param("tokenizer_auditory_dim", "Tokenizer", "Tokenizer Auditory Dim",
            "AetherCortex --tokenizer-auditory-dim (default 472)",
            0.0f, 4720.0f, true, { tokenizerAuditoryDim.toFloat() }, { tokenizerAuditoryDim = it.toInt() }),
        Param("text_canvas_h", "Tokenizer", "Text Canvas H",
            "AetherCortex --text-canvas-h (default 128)",
            0.0f, 1280.0f, true, { textCanvasH.toFloat() }, { textCanvasH = it.toInt() }),
        Param("text_canvas_w", "Tokenizer", "Text Canvas W",
            "AetherCortex --text-canvas-w (default 128)",
            0.0f, 1280.0f, true, { textCanvasW.toFloat() }, { textCanvasW = it.toInt() }),
        Param("text_font_scale", "Tokenizer", "Text Font Scale",
            "AetherCortex --text-font-scale (default 1.3)",
            0.0f, 13.0f, false, { textFontScale }, { textFontScale = it }),
        Param("text_thickness", "Tokenizer", "Text Thickness",
            "AetherCortex --text-thickness (default 3)",
            0.0f, 30.0f, true, { textThickness.toFloat() }, { textThickness = it.toInt() }),
        Param("tokenizer_time_steps", "Tokenizer", "Tokenizer Time Steps",
            "AetherCortex --tokenizer-time-steps (default 60)",
            0.0f, 600.0f, true, { tokenizerTimeSteps.toFloat() }, { tokenizerTimeSteps = it.toInt() }),
        Param("text_slot_steps", "Tokenizer", "Text Slot Steps",
            "AetherCortex --text-slot-steps (default 2)",
            0.0f, 20.0f, true, { textSlotSteps.toFloat() }, { textSlotSteps = it.toInt() }),
        Param("dialogue_listen_slots", "Tokenizer", "Dialogue Listen Slots",
            "AetherCortex --dialogue-listen-slots (default 10)",
            0.0f, 100.0f, true, { dialogueListenSlots.toFloat() }, { dialogueListenSlots = it.toInt() }),
        Param("forward_chunk_steps", "Tokenizer", "Forward Chunk Steps",
            "AetherCortex --forward-chunk-steps (default 2)",
            0.0f, 20.0f, true, { forwardChunkSteps.toFloat() }, { forwardChunkSteps = it.toInt() }),
        Param("ctrl_spike_amplitude", "Tokenizer", "Ctrl Spike Amplitude",
            "AetherCortex --ctrl-spike-amplitude (default 1.0)",
            0.0f, 10.0f, false, { ctrlSpikeAmplitude }, { ctrlSpikeAmplitude = it }),
        Param("frame_amplitude", "Tokenizer", "Frame Amplitude",
            "AetherCortex --frame-amplitude (default 1.0)",
            0.0f, 10.0f, false, { frameAmplitude }, { frameAmplitude = it }),
        Param("trainer_control_loss_weight", "Tokenizer", "Trainer Control Loss Weight",
            "AetherCortex --trainer-control-loss-weight (default 1.0)",
            0.0f, 10.0f, false, { trainerControlLossWeight }, { trainerControlLossWeight = it }),
        Param("text_pad_weight", "Tokenizer", "Text Pad Weight",
            "AetherCortex --text-pad-weight (default 0.05)",
            0.0f, 1.0f, false, { textPadWeight }, { textPadWeight = it }),
        Param("trainer_prediction_loss_weight", "Tokenizer", "Trainer Prediction Loss Weight",
            "AetherCortex --trainer-prediction-loss-weight (default 1.0)",
            0.0f, 10.0f, false, { trainerPredictionLossWeight }, { trainerPredictionLossWeight = it }),
        Param("trainer_word_loss_weight", "Tokenizer", "Trainer Word Loss Weight",
            "AetherCortex --trainer-word-loss-weight (default 4.0)",
            0.0f, 40.0f, false, { trainerWordLossWeight }, { trainerWordLossWeight = it }),
        Param("trainer_grad_clip", "Tokenizer", "Trainer Grad Clip",
            "AetherCortex --trainer-grad-clip (default 1.0)",
            0.0f, 10.0f, false, { trainerGradClip }, { trainerGradClip = it }),
        Param("word_band_low", "Tokenizer", "Word Band Low",
            "AetherCortex --word-band-low (default 344)",
            0.0f, 3440.0f, true, { wordBandLow.toFloat() }, { wordBandLow = it.toInt() }),
        Param("word_band_width", "Tokenizer", "Word Band Width",
            "AetherCortex --word-band-width (default 128)",
            0.0f, 1280.0f, true, { wordBandWidth.toFloat() }, { wordBandWidth = it.toInt() }),
        Param("word_persistence_decay", "Tokenizer", "Word Persistence Decay",
            "AetherCortex --word-persistence-decay (default 0.75)",
            0.0f, 7.5f, false, { wordPersistenceDecay }, { wordPersistenceDecay = it }),
        Param("dialogue_time_steps", "Tokenizer", "Dialogue Time Steps",
            "AetherCortex --dialogue-time-steps (default 40)",
            0.0f, 400.0f, true, { dialogueTimeSteps.toFloat() }, { dialogueTimeSteps = it.toInt() }),
        Param("hippocampus_salience_gate", "Tokenizer", "Hippocampus Salience Gate",
            "AetherCortex --hippocampus-salience-gate (default 1.0)",
            0.0f, 10.0f, false, { hippocampusSalienceGate }, { hippocampusSalienceGate = it }),
        Param("text_saccade_canvas_w", "Tokenizer", "Text Saccade Canvas W",
            "AetherCortex --text-saccade-canvas-w (default 384)",
            0.0f, 3840.0f, true, { textSaccadeCanvasW.toFloat() }, { textSaccadeCanvasW = it.toInt() }),
        Param("decoder_visual_shape_c", "Motor decoder", "Decoder Visual Shape C",
            "AetherCortex --decoder-visual-shape-c (default 3)",
            0.0f, 30.0f, true, { decoderVisualShapeC.toFloat() }, { decoderVisualShapeC = it.toInt() }),
        Param("decoder_visual_shape_h", "Motor decoder", "Decoder Visual Shape H",
            "AetherCortex --decoder-visual-shape-h (default 128)",
            0.0f, 1280.0f, true, { decoderVisualShapeH.toFloat() }, { decoderVisualShapeH = it.toInt() }),
        Param("decoder_visual_shape_w", "Motor decoder", "Decoder Visual Shape W",
            "AetherCortex --decoder-visual-shape-w (default 128)",
            0.0f, 1280.0f, true, { decoderVisualShapeW.toFloat() }, { decoderVisualShapeW = it.toInt() }),
        Param("decoder_motor_gain", "Motor decoder", "Decoder Motor Gain",
            "AetherCortex --decoder-motor-gain (default 1.0)",
            0.0f, 10.0f, false, { decoderMotorGain }, { decoderMotorGain = it }),
        Param("decoder_video_fps", "Motor decoder", "Decoder Video Fps",
            "AetherCortex --decoder-video-fps (default 5)",
            0.0f, 50.0f, true, { decoderVideoFps.toFloat() }, { decoderVideoFps = it.toInt() }),
        Param("decoder_video_upscale", "Motor decoder", "Decoder Video Upscale",
            "AetherCortex --decoder-video-upscale (default 256)",
            0.0f, 2560.0f, true, { decoderVideoUpscale.toFloat() }, { decoderVideoUpscale = it.toInt() }),
        Param("decoder_phosphor_prev_weight", "Motor decoder", "Decoder Phosphor Prev Weight",
            "AetherCortex --decoder-phosphor-prev-weight (default 0.75)",
            0.0f, 7.5f, false, { decoderPhosphorPrevWeight }, { decoderPhosphorPrevWeight = it }),
        Param("decoder_phosphor_new_weight", "Motor decoder", "Decoder Phosphor New Weight",
            "AetherCortex --decoder-phosphor-new-weight (default 0.8)",
            0.0f, 8.0f, false, { decoderPhosphorNewWeight }, { decoderPhosphorNewWeight = it }),
        Param("decoder_burst_threshold", "Motor decoder", "Decoder Burst Threshold",
            "AetherCortex --decoder-burst-threshold (default 4.0)",
            0.0f, 40.0f, false, { decoderBurstThreshold }, { decoderBurstThreshold = it }),
        Param("decoder_slot_min_rate", "Motor decoder", "Decoder Slot Min Rate",
            "AetherCortex --decoder-slot-min-rate (default 0.05)",
            0.0f, 1.0f, false, { decoderSlotMinRate }, { decoderSlotMinRate = it }),
        Param("decoder_ascii_low", "Motor decoder", "Decoder Ascii Low",
            "AetherCortex --decoder-ascii-low (default 32)",
            0.0f, 320.0f, true, { decoderAsciiLow.toFloat() }, { decoderAsciiLow = it.toInt() }),
        Param("decoder_ascii_high", "Motor decoder", "Decoder Ascii High",
            "AetherCortex --decoder-ascii-high (default 127)",
            0.0f, 1270.0f, true, { decoderAsciiHigh.toFloat() }, { decoderAsciiHigh = it.toInt() }),
        Param("decoder_wta_threshold", "Motor decoder", "Decoder Wta Threshold",
            "AetherCortex --decoder-wta-threshold (default 0.5)",
            0.0f, 5.0f, false, { decoderWtaThreshold }, { decoderWtaThreshold = it }),
        Param("decoder_burst_min_activity", "Motor decoder", "Decoder Burst Min Activity",
            "AetherCortex --decoder-burst-min-activity (default 0.01)",
            0.0f, 1.0f, false, { decoderBurstMinActivity }, { decoderBurstMinActivity = it }),
        Param("decoder_max_text_length", "Motor decoder", "Decoder Max Text Length",
            "AetherCortex --decoder-max-text-length (default 32)",
            0.0f, 320.0f, true, { decoderMaxTextLength.toFloat() }, { decoderMaxTextLength = it.toInt() }),
        Param("decoder_sample_rate", "Motor decoder", "Decoder Sample Rate",
            "AetherCortex --decoder-sample-rate (default 44100)",
            0.0f, 441000.0f, true, { decoderSampleRate.toFloat() }, { decoderSampleRate = it.toInt() }),
        Param("speech_sample_rate", "Speech vocoder and articulation", "Speech Sample Rate",
            "AetherCortex --speech-sample-rate (default 16000)",
            0.0f, 160000.0f, true, { speechSampleRate.toFloat() }, { speechSampleRate = it.toInt() }),
        Param("speech_n_mels", "Speech vocoder and articulation", "Speech N Mels",
            "AetherCortex --speech-n-mels (default 32)",
            0.0f, 320.0f, true, { speechNMels.toFloat() }, { speechNMels = it.toInt() }),
        Param("speech_n_fft", "Speech vocoder and articulation", "Speech N Fft",
            "AetherCortex --speech-n-fft (default 512)",
            0.0f, 5120.0f, true, { speechNFft.toFloat() }, { speechNFft = it.toInt() }),
        Param("speech_hop_ms", "Speech vocoder and articulation", "Speech Hop Ms",
            "AetherCortex --speech-hop-ms (default 10.0)",
            0.0f, 100.0f, false, { speechHopMs }, { speechHopMs = it }),
        Param("speech_win_ms", "Speech vocoder and articulation", "Speech Win Ms",
            "AetherCortex --speech-win-ms (default 25.0)",
            0.0f, 250.0f, false, { speechWinMs }, { speechWinMs = it }),
        Param("speech_f_min", "Speech vocoder and articulation", "Speech F Min",
            "AetherCortex --speech-f-min (default 50.0)",
            0.0f, 500.0f, false, { speechFMin }, { speechFMin = it }),
        Param("speech_f_max", "Speech vocoder and articulation", "Speech F Max",
            "AetherCortex --speech-f-max (default 7600.0)",
            0.0f, 76000.0f, false, { speechFMax }, { speechFMax = it }),
        Param("speech_top_db", "Speech vocoder and articulation", "Speech Top Db",
            "AetherCortex --speech-top-db (default 60.0)",
            0.0f, 600.0f, false, { speechTopDb }, { speechTopDb = it }),
        Param("speech_preemphasis", "Speech vocoder and articulation", "Speech Preemphasis",
            "AetherCortex --speech-preemphasis (default 0.97)",
            0.0f, 9.7f, false, { speechPreemphasis }, { speechPreemphasis = it }),
        Param("speech_griffin_lim_iters", "Speech vocoder and articulation", "Speech Griffin Lim Iters",
            "AetherCortex --speech-griffin-lim-iters (default 60)",
            0.0f, 600.0f, true, { speechGriffinLimIters.toFloat() }, { speechGriffinLimIters = it.toInt() }),
        Param("speech_f0_start", "Speech vocoder and articulation", "Speech F0 Start",
            "AetherCortex --speech-f0-start (default 130.0)",
            0.0f, 1300.0f, false, { speechF0Start }, { speechF0Start = it }),
        Param("speech_f0_end", "Speech vocoder and articulation", "Speech F0 End",
            "AetherCortex --speech-f0-end (default 100.0)",
            0.0f, 1000.0f, false, { speechF0End }, { speechF0End = it }),
        Param("speech_max_harmonics", "Speech vocoder and articulation", "Speech Max Harmonics",
            "AetherCortex --speech-max-harmonics (default 80)",
            0.0f, 800.0f, true, { speechMaxHarmonics.toFloat() }, { speechMaxHarmonics = it.toInt() }),
        Param("speech_burst_level", "Speech vocoder and articulation", "Speech Burst Level",
            "AetherCortex --speech-burst-level (default 0.12)",
            0.0f, 1.2f, false, { speechBurstLevel }, { speechBurstLevel = it }),
        Param("speech_prefer_recordings", "Speech vocoder and articulation", "Speech Prefer Recordings",
            "AetherCortex --speech-prefer-recordings (default False)",
            0.0f, 1.0f, false, { speechPreferRecordings }, { speechPreferRecordings = it }),
        Param("artic_band_low", "Speech vocoder and articulation", "Artic Band Low",
            "AetherCortex --artic-band-low (default 130)",
            0.0f, 1300.0f, true, { articBandLow.toFloat() }, { articBandLow = it.toInt() }),
        Param("artic_motor_units", "Speech vocoder and articulation", "Artic Motor Units",
            "AetherCortex --artic-motor-units (default 5)",
            0.0f, 50.0f, true, { articMotorUnits.toFloat() }, { articMotorUnits = it.toInt() }),
        Param("artic_muscle_frames", "Speech vocoder and articulation", "Artic Muscle Frames",
            "AetherCortex --artic-muscle-frames (default 3)",
            0.0f, 30.0f, true, { articMuscleFrames.toFloat() }, { articMuscleFrames = it.toInt() }),
        Param("artic_min_level", "Speech vocoder and articulation", "Artic Min Level",
            "AetherCortex --artic-min-level (default 0.02)",
            0.0f, 1.0f, false, { articMinLevel }, { articMinLevel = it }),
        Param("speech_cepstral_coeffs", "Speech vocoder and articulation", "Speech Cepstral Coeffs",
            "AetherCortex --speech-cepstral-coeffs (default 16)",
            0.0f, 160.0f, true, { speechCepstralCoeffs.toFloat() }, { speechCepstralCoeffs = it.toInt() }),
        Param("phoneme_band_low", "Speech vocoder and articulation", "Phoneme Band Low",
            "AetherCortex --phoneme-band-low (default 300)",
            0.0f, 3000.0f, true, { phonemeBandLow.toFloat() }, { phonemeBandLow = it.toInt() }),
        Param("phoneme_band_width", "Speech vocoder and articulation", "Phoneme Band Width",
            "AetherCortex --phoneme-band-width (default 44)",
            0.0f, 440.0f, true, { phonemeBandWidth.toFloat() }, { phonemeBandWidth = it.toInt() }),
        Param("phoneme_min_frames", "Speech vocoder and articulation", "Phoneme Min Frames",
            "AetherCortex --phoneme-min-frames (default 1)",
            0.0f, 10.0f, true, { phonemeMinFrames.toFloat() }, { phonemeMinFrames = it.toInt() }),
        Param("phoneme_decode_window", "Speech vocoder and articulation", "Phoneme Decode Window",
            "AetherCortex --phoneme-decode-window (default 3)",
            0.0f, 30.0f, true, { phonemeDecodeWindow.toFloat() }, { phonemeDecodeWindow = it.toInt() }),
        Param("phoneme_silence_weight", "Speech vocoder and articulation", "Phoneme Silence Weight",
            "AetherCortex --phoneme-silence-weight (default 0.08)",
            0.0f, 1.0f, false, { phonemeSilenceWeight }, { phonemeSilenceWeight = it }),
        Param("trainer_phoneme_loss_weight", "Speech vocoder and articulation", "Trainer Phoneme Loss Weight",
            "AetherCortex --trainer-phoneme-loss-weight (default 1.0)",
            0.0f, 10.0f, false, { trainerPhonemeLossWeight }, { trainerPhonemeLossWeight = it }),
        Param("larynx_band_low", "Speech vocoder and articulation", "Larynx Band Low",
            "AetherCortex --larynx-band-low (default 290)",
            0.0f, 2900.0f, true, { larynxBandLow.toFloat() }, { larynxBandLow = it.toInt() }),
        Param("larynx_units", "Speech vocoder and articulation", "Larynx Units",
            "AetherCortex --larynx-units (default 10)",
            0.0f, 100.0f, true, { larynxUnits.toFloat() }, { larynxUnits = it.toInt() }),
        Param("larynx_smooth_frames", "Speech vocoder and articulation", "Larynx Smooth Frames",
            "AetherCortex --larynx-smooth-frames (default 9)",
            0.0f, 90.0f, true, { larynxSmoothFrames.toFloat() }, { larynxSmoothFrames = it.toInt() }),
        Param("voice_f0_min", "Speech vocoder and articulation", "Voice F0 Min",
            "AetherCortex --voice-f0-min (default 95.0)",
            0.0f, 950.0f, false, { voiceF0Min }, { voiceF0Min = it }),
        Param("voice_f0_max", "Speech vocoder and articulation", "Voice F0 Max",
            "AetherCortex --voice-f0-max (default 255.0)",
            0.0f, 2550.0f, false, { voiceF0Max }, { voiceF0Max = it }),
        Param("voice_f0_fallback", "Speech vocoder and articulation", "Voice F0 Fallback",
            "AetherCortex --voice-f0-fallback (default 165.0)",
            0.0f, 1650.0f, false, { voiceF0Fallback }, { voiceF0Fallback = it }),
        Param("voice_vtl_warp", "Speech vocoder and articulation", "Voice Vtl Warp",
            "AetherCortex --voice-vtl-warp (default 0.92)",
            0.0f, 9.200000000000001f, false, { voiceVtlWarp }, { voiceVtlWarp = it }),
        Param("voice_breathiness", "Speech vocoder and articulation", "Voice Breathiness",
            "AetherCortex --voice-breathiness (default 0.08)",
            0.0f, 1.0f, false, { voiceBreathiness }, { voiceBreathiness = it }),
        Param("voice_source_rolloff", "Speech vocoder and articulation", "Voice Source Rolloff",
            "AetherCortex --voice-source-rolloff (default 1.0)",
            0.0f, 10.0f, false, { voiceSourceRolloff }, { voiceSourceRolloff = it }),
        Param("trainer_artic_loss_weight", "Speech vocoder and articulation", "Trainer Artic Loss Weight",
            "AetherCortex --trainer-artic-loss-weight (default 4.0)",
            0.0f, 40.0f, false, { trainerArticLossWeight }, { trainerArticLossWeight = it }),
        Param("loader_visual_target_w", "Multimedia loader", "Loader Visual Target W",
            "AetherCortex --loader-visual-target-w (default 32)",
            0.0f, 320.0f, true, { loaderVisualTargetW.toFloat() }, { loaderVisualTargetW = it.toInt() }),
        Param("loader_visual_target_h", "Multimedia loader", "Loader Visual Target H",
            "AetherCortex --loader-visual-target-h (default 32)",
            0.0f, 320.0f, true, { loaderVisualTargetH.toFloat() }, { loaderVisualTargetH = it.toInt() }),
    )

    private fun params1(): List<Param> = listOf(
        Param("loader_foveal_field_multiplier", "Multimedia loader", "Loader Foveal Field Multiplier",
            "AetherCortex --loader-foveal-field-multiplier (default 2)",
            0.0f, 20.0f, true, { loaderFovealFieldMultiplier.toFloat() }, { loaderFovealFieldMultiplier = it.toInt() }),
        Param("loader_curriculum_min_resolution", "Multimedia loader", "Loader Curriculum Min Resolution",
            "AetherCortex --loader-curriculum-min-resolution (default 4)",
            0.0f, 40.0f, true, { loaderCurriculumMinResolution.toFloat() }, { loaderCurriculumMinResolution = it.toInt() }),
        Param("loader_curriculum_resolution_ramp", "Multimedia loader", "Loader Curriculum Resolution Ramp",
            "AetherCortex --loader-curriculum-resolution-ramp (default 4.0)",
            0.0f, 40.0f, false, { loaderCurriculumResolutionRamp }, { loaderCurriculumResolutionRamp = it }),
        Param("loader_max_frames", "Multimedia loader", "Loader Max Frames",
            "AetherCortex --loader-max-frames (default 2)",
            0.0f, 20.0f, true, { loaderMaxFrames.toFloat() }, { loaderMaxFrames = it.toInt() }),
        Param("loader_dummy_audio_length", "Multimedia loader", "Loader Dummy Audio Length",
            "AetherCortex --loader-dummy-audio-length (default 500)",
            0.0f, 5000.0f, true, { loaderDummyAudioLength.toFloat() }, { loaderDummyAudioLength = it.toInt() }),
        Param("curriculum_required_stable_steps", "Curriculum", "Curriculum Required Stable Steps",
            "AetherCortex --curriculum-required-stable-steps (default 100)",
            0.0f, 1000.0f, true, { curriculumRequiredStableSteps.toFloat() }, { curriculumRequiredStableSteps = it.toInt() }),
        Param("curriculum_loss_threshold", "Curriculum", "Curriculum Loss Threshold",
            "AetherCortex --curriculum-loss-threshold (default 50.0)",
            0.0f, 500.0f, false, { curriculumLossThreshold }, { curriculumLossThreshold = it }),
        Param("trainer_base_lr", "Trainer / homeostasis", "Trainer Base Lr",
            "AetherCortex --trainer-base-lr (default 0.0003)",
            0.0f, 1.0f, false, { trainerBaseLr }, { trainerBaseLr = it }),
        Param("trainer_metabolic_cost_init", "Trainer / homeostasis", "Trainer Metabolic Cost Init",
            "AetherCortex --trainer-metabolic-cost-init (default 0.2)",
            0.0f, 2.0f, false, { trainerMetabolicCostInit }, { trainerMetabolicCostInit = it }),
        Param("trainer_pos_weight_init", "Trainer / homeostasis", "Trainer Pos Weight Init",
            "AetherCortex --trainer-pos-weight-init (default 30.0)",
            0.0f, 300.0f, false, { trainerPosWeightInit }, { trainerPosWeightInit = it }),
        Param("trainer_metabolic_activity_high", "Trainer / homeostasis", "Trainer Metabolic Activity High",
            "AetherCortex --trainer-metabolic-activity-high (default 0.08)",
            0.0f, 1.0f, false, { trainerMetabolicActivityHigh }, { trainerMetabolicActivityHigh = it }),
        Param("trainer_metabolic_cost_increment", "Trainer / homeostasis", "Trainer Metabolic Cost Increment",
            "AetherCortex --trainer-metabolic-cost-increment (default 0.1)",
            0.0f, 1.0f, false, { trainerMetabolicCostIncrement }, { trainerMetabolicCostIncrement = it }),
        Param("trainer_metabolic_activity_low", "Trainer / homeostasis", "Trainer Metabolic Activity Low",
            "AetherCortex --trainer-metabolic-activity-low (default 0.03)",
            0.0f, 1.0f, false, { trainerMetabolicActivityLow }, { trainerMetabolicActivityLow = it }),
        Param("trainer_metabolic_cost_decrement", "Trainer / homeostasis", "Trainer Metabolic Cost Decrement",
            "AetherCortex --trainer-metabolic-cost-decrement (default 0.05)",
            0.0f, 1.0f, false, { trainerMetabolicCostDecrement }, { trainerMetabolicCostDecrement = it }),
        Param("trainer_metabolic_cost_min", "Trainer / homeostasis", "Trainer Metabolic Cost Min",
            "AetherCortex --trainer-metabolic-cost-min (default 0.1)",
            0.0f, 1.0f, false, { trainerMetabolicCostMin }, { trainerMetabolicCostMin = it }),
        Param("trainer_metabolic_cost_max", "Trainer / homeostasis", "Trainer Metabolic Cost Max",
            "AetherCortex --trainer-metabolic-cost-max (default 10.0)",
            0.0f, 100.0f, false, { trainerMetabolicCostMax }, { trainerMetabolicCostMax = it }),
        Param("trainer_coma_activity_threshold", "Trainer / homeostasis", "Trainer Coma Activity Threshold",
            "AetherCortex --trainer-coma-activity-threshold (default 0.0001)",
            0.0f, 1.0f, false, { trainerComaActivityThreshold }, { trainerComaActivityThreshold = it }),
        Param("trainer_coma_noise_level", "Trainer / homeostasis", "Trainer Coma Noise Level",
            "AetherCortex --trainer-coma-noise-level (default 0.4)",
            0.0f, 4.0f, false, { trainerComaNoiseLevel }, { trainerComaNoiseLevel = it }),
        Param("trainer_faint_activity_threshold", "Trainer / homeostasis", "Trainer Faint Activity Threshold",
            "AetherCortex --trainer-faint-activity-threshold (default 0.01)",
            0.0f, 1.0f, false, { trainerFaintActivityThreshold }, { trainerFaintActivityThreshold = it }),
        Param("trainer_faint_noise_level", "Trainer / homeostasis", "Trainer Faint Noise Level",
            "AetherCortex --trainer-faint-noise-level (default 0.15)",
            0.0f, 1.5f, false, { trainerFaintNoiseLevel }, { trainerFaintNoiseLevel = it }),
        Param("trainer_seizure_activity_threshold", "Trainer / homeostasis", "Trainer Seizure Activity Threshold",
            "AetherCortex --trainer-seizure-activity-threshold (default 0.2)",
            0.0f, 2.0f, false, { trainerSeizureActivityThreshold }, { trainerSeizureActivityThreshold = it }),
        Param("trainer_cooling_exponent", "Trainer / homeostasis", "Trainer Cooling Exponent",
            "AetherCortex --trainer-cooling-exponent (default -20.0)",
            -200.0f, 1.0f, false, { trainerCoolingExponent }, { trainerCoolingExponent = it }),
        Param("trainer_active_threshold", "Trainer / homeostasis", "Trainer Active Threshold",
            "AetherCortex --trainer-active-threshold (default 0.1)",
            0.0f, 1.0f, false, { trainerActiveThreshold }, { trainerActiveThreshold = it }),
        Param("trainer_noise_decay_rate", "Trainer / homeostasis", "Trainer Noise Decay Rate",
            "AetherCortex --trainer-noise-decay-rate (default 0.2)",
            0.0f, 2.0f, false, { trainerNoiseDecayRate }, { trainerNoiseDecayRate = it }),
        Param("trainer_stagnation_delta_threshold", "Trainer / homeostasis", "Trainer Stagnation Delta Threshold",
            "AetherCortex --trainer-stagnation-delta-threshold (default 0.002)",
            0.0f, 1.0f, false, { trainerStagnationDeltaThreshold }, { trainerStagnationDeltaThreshold = it }),
        Param("trainer_stagnation_activity_threshold", "Trainer / homeostasis", "Trainer Stagnation Activity Threshold",
            "AetherCortex --trainer-stagnation-activity-threshold (default 0.05)",
            0.0f, 1.0f, false, { trainerStagnationActivityThreshold }, { trainerStagnationActivityThreshold = it }),
        Param("trainer_seizure_reset_threshold", "Trainer / homeostasis", "Trainer Seizure Reset Threshold",
            "AetherCortex --trainer-seizure-reset-threshold (default 0.5)",
            0.0f, 5.0f, false, { trainerSeizureResetThreshold }, { trainerSeizureResetThreshold = it }),
        Param("trainer_victory_reset_threshold", "Trainer / homeostasis", "Trainer Victory Reset Threshold",
            "AetherCortex --trainer-victory-reset-threshold (default 0.07)",
            0.0f, 1.0f, false, { trainerVictoryResetThreshold }, { trainerVictoryResetThreshold = it }),
        Param("trainer_pos_weight_victory_compare", "Trainer / homeostasis", "Trainer Pos Weight Victory Compare",
            "AetherCortex --trainer-pos-weight-victory-compare (default 30.0)",
            0.0f, 300.0f, false, { trainerPosWeightVictoryCompare }, { trainerPosWeightVictoryCompare = it }),
        Param("trainer_pos_weight_victory_decrement", "Trainer / homeostasis", "Trainer Pos Weight Victory Decrement",
            "AetherCortex --trainer-pos-weight-victory-decrement (default 5.0)",
            0.0f, 50.0f, false, { trainerPosWeightVictoryDecrement }, { trainerPosWeightVictoryDecrement = it }),
        Param("trainer_adrenaline_stagnation_count", "Trainer / homeostasis", "Trainer Adrenaline Stagnation Count",
            "AetherCortex --trainer-adrenaline-stagnation-count (default 3)",
            0.0f, 30.0f, true, { trainerAdrenalineStagnationCount.toFloat() }, { trainerAdrenalineStagnationCount = it.toInt() }),
        Param("trainer_adrenaline_activity_ceiling", "Trainer / homeostasis", "Trainer Adrenaline Activity Ceiling",
            "AetherCortex --trainer-adrenaline-activity-ceiling (default 0.2)",
            0.0f, 2.0f, false, { trainerAdrenalineActivityCeiling }, { trainerAdrenalineActivityCeiling = it }),
        Param("trainer_adrenaline_lr", "Trainer / homeostasis", "Trainer Adrenaline Lr",
            "AetherCortex --trainer-adrenaline-lr (default 0.001)",
            0.0f, 1.0f, false, { trainerAdrenalineLr }, { trainerAdrenalineLr = it }),
        Param("trainer_adrenaline_pos_weight_increment", "Trainer / homeostasis", "Trainer Adrenaline Pos Weight Increment",
            "AetherCortex --trainer-adrenaline-pos-weight-increment (default 10.0)",
            0.0f, 100.0f, false, { trainerAdrenalinePosWeightIncrement }, { trainerAdrenalinePosWeightIncrement = it }),
        Param("trainer_reward_suppression_threshold", "Trainer / homeostasis", "Trainer Reward Suppression Threshold",
            "AetherCortex --trainer-reward-suppression-threshold (default 0.8)",
            0.0f, 8.0f, false, { trainerRewardSuppressionThreshold }, { trainerRewardSuppressionThreshold = it }),
        Param("trainer_reward_suppression_value", "Trainer / homeostasis", "Trainer Reward Suppression Value",
            "AetherCortex --trainer-reward-suppression-value (default 5.0)",
            0.0f, 50.0f, false, { trainerRewardSuppressionValue }, { trainerRewardSuppressionValue = it }),
        Param("trainer_amygdala_tension_multiplier", "Trainer / homeostasis", "Trainer Amygdala Tension Multiplier",
            "AetherCortex --trainer-amygdala-tension-multiplier (default 2.0)",
            0.0f, 20.0f, false, { trainerAmygdalaTensionMultiplier }, { trainerAmygdalaTensionMultiplier = it }),
        Param("trainer_pos_weight_min", "Trainer / homeostasis", "Trainer Pos Weight Min",
            "AetherCortex --trainer-pos-weight-min (default 5.0)",
            0.0f, 50.0f, false, { trainerPosWeightMin }, { trainerPosWeightMin = it }),
        Param("trainer_pos_weight_max", "Trainer / homeostasis", "Trainer Pos Weight Max",
            "AetherCortex --trainer-pos-weight-max (default 100.0)",
            0.0f, 1000.0f, false, { trainerPosWeightMax }, { trainerPosWeightMax = it }),
        Param("trainer_dopamine_floor", "Trainer / homeostasis", "Trainer Dopamine Floor",
            "AetherCortex --trainer-dopamine-floor (default 0.25)",
            0.0f, 2.5f, false, { trainerDopamineFloor }, { trainerDopamineFloor = it }),
        Param("trainer_metabolic_tax_base", "Trainer / homeostasis", "Trainer Metabolic Tax Base",
            "AetherCortex --trainer-metabolic-tax-base (default 0.01)",
            0.0f, 1.0f, false, { trainerMetabolicTaxBase }, { trainerMetabolicTaxBase = it }),
        Param("trainer_metabolic_tax_scale", "Trainer / homeostasis", "Trainer Metabolic Tax Scale",
            "AetherCortex --trainer-metabolic-tax-scale (default 0.2)",
            0.0f, 2.0f, false, { trainerMetabolicTaxScale }, { trainerMetabolicTaxScale = it }),
        Param("trainer_metabolic_cost_bio_min", "Trainer / homeostasis", "Trainer Metabolic Cost Bio Min",
            "AetherCortex --trainer-metabolic-cost-bio-min (default 0.01)",
            0.0f, 1.0f, false, { trainerMetabolicCostBioMin }, { trainerMetabolicCostBioMin = it }),
        Param("trainer_metabolic_cost_bio_max", "Trainer / homeostasis", "Trainer Metabolic Cost Bio Max",
            "AetherCortex --trainer-metabolic-cost-bio-max (default 2.0)",
            0.0f, 20.0f, false, { trainerMetabolicCostBioMax }, { trainerMetabolicCostBioMax = it }),
        Param("trainer_scaled_reward_multiplier", "Trainer / homeostasis", "Trainer Scaled Reward Multiplier",
            "AetherCortex --trainer-scaled-reward-multiplier (default 10.0)",
            0.0f, 100.0f, false, { trainerScaledRewardMultiplier }, { trainerScaledRewardMultiplier = it }),
        Param("trainer_pos_weight_bio_min", "Trainer / homeostasis", "Trainer Pos Weight Bio Min",
            "AetherCortex --trainer-pos-weight-bio-min (default 1.0)",
            0.0f, 10.0f, false, { trainerPosWeightBioMin }, { trainerPosWeightBioMin = it }),
        Param("trainer_pos_weight_bio_max", "Trainer / homeostasis", "Trainer Pos Weight Bio Max",
            "AetherCortex --trainer-pos-weight-bio-max (default 50.0)",
            0.0f, 500.0f, false, { trainerPosWeightBioMax }, { trainerPosWeightBioMax = it }),
        Param("trainer_validation_good_threshold", "Trainer / homeostasis", "Trainer Validation Good Threshold",
            "AetherCortex --trainer-validation-good-threshold (default 1.05)",
            0.0f, 10.5f, false, { trainerValidationGoodThreshold }, { trainerValidationGoodThreshold = it }),
        Param("trainer_validation_bad_threshold", "Trainer / homeostasis", "Trainer Validation Bad Threshold",
            "AetherCortex --trainer-validation-bad-threshold (default 0.8)",
            0.0f, 8.0f, false, { trainerValidationBadThreshold }, { trainerValidationBadThreshold = it }),
        Param("trainer_backprop_lr", "Trainer / homeostasis", "Trainer Backprop Lr",
            "AetherCortex --trainer-backprop-lr (default 0.0001)",
            0.0f, 1.0f, false, { trainerBackpropLr }, { trainerBackpropLr = it }),
        Param("trainer_vision_dropout_probability", "Trainer / homeostasis", "Trainer Vision Dropout Probability",
            "AetherCortex --trainer-vision-dropout-probability (default 0.1)",
            0.0f, 1.0f, false, { trainerVisionDropoutProbability }, { trainerVisionDropoutProbability = it }),
        Param("trainer_word_mastery_active_threshold", "Trainer / homeostasis", "Trainer Word Mastery Active Threshold",
            "AetherCortex --trainer-word-mastery-active-threshold (default 0.05)",
            0.0f, 1.0f, false, { trainerWordMasteryActiveThreshold }, { trainerWordMasteryActiveThreshold = it }),
        Param("trainer_text_loss_weight", "Trainer / homeostasis", "Trainer Text Loss Weight",
            "AetherCortex --trainer-text-loss-weight (default 4.0)",
            0.0f, 40.0f, false, { trainerTextLossWeight }, { trainerTextLossWeight = it }),
        Param("trainer_visual_loss_weight", "Trainer / homeostasis", "Trainer Visual Loss Weight",
            "AetherCortex --trainer-visual-loss-weight (default 1.0)",
            0.0f, 10.0f, false, { trainerVisualLossWeight }, { trainerVisualLossWeight = it }),
        Param("default_epochs", "train.py", "Default Epochs",
            "AetherCortex --default-epochs (default 100)",
            0.0f, 1000.0f, true, { defaultEpochs.toFloat() }, { defaultEpochs = it.toInt() }),
        Param("text_chunk_size", "train.py", "Text Chunk Size",
            "AetherCortex --text-chunk-size (default 6)",
            0.0f, 60.0f, true, { textChunkSize.toFloat() }, { textChunkSize = it.toInt() }),
        Param("epochs_fallback", "train.py", "Epochs Fallback",
            "AetherCortex --epochs-fallback (default 1000)",
            0.0f, 10000.0f, true, { epochsFallback.toFloat() }, { epochsFallback = it.toInt() }),
        Param("replay_buffer_size", "train.py", "Replay Buffer Size",
            "AetherCortex --replay-buffer-size (default 50)",
            0.0f, 500.0f, true, { replayBufferSize.toFloat() }, { replayBufferSize = it.toInt() }),
        Param("reactive_sleep_threshold", "train.py", "Reactive Sleep Threshold",
            "AetherCortex --reactive-sleep-threshold (default 0.25)",
            0.0f, 2.5f, false, { reactiveSleepThreshold }, { reactiveSleepThreshold = it }),
        Param("cranky_counter_threshold", "train.py", "Cranky Counter Threshold",
            "AetherCortex --cranky-counter-threshold (default 3)",
            0.0f, 30.0f, true, { crankyCounterThreshold.toFloat() }, { crankyCounterThreshold = it.toInt() }),
        Param("fovea_scale", "train.py", "Fovea Scale",
            "AetherCortex --fovea-scale (default 2.0)",
            0.0f, 20.0f, false, { foveaScale }, { foveaScale = it }),
        Param("fovea_smoothing", "train.py", "Fovea Smoothing",
            "AetherCortex --fovea-smoothing (default 0.9)",
            0.0f, 9.0f, false, { foveaSmoothing }, { foveaSmoothing = it }),
        Param("checkpoint_interval", "train.py", "Checkpoint Interval",
            "AetherCortex --checkpoint-interval (default 10)",
            0.0f, 100.0f, true, { checkpointInterval.toFloat() }, { checkpointInterval = it.toInt() }),
        Param("validation_interval_epochs", "Validation / testing", "Validation Interval Epochs",
            "AetherCortex --validation-interval-epochs (default 1)",
            0.0f, 10.0f, true, { validationIntervalEpochs.toFloat() }, { validationIntervalEpochs = it.toInt() }),
        Param("min_dataset_size_mb", "Dataset downloads", "Min Dataset Size",
            "AetherCortex --min-dataset-size (default 0)",
            0.0f, 1.0f, true, { minDatasetSizeMb.toFloat() }, { minDatasetSizeMb = it.toInt() }),
        Param("max_dataset_size_mb", "Dataset downloads", "Max Dataset Size",
            "AetherCortex --max-dataset-size (default 2048)",
            0.0f, 20480.0f, true, { maxDatasetSizeMb.toFloat() }, { maxDatasetSizeMb = it.toInt() }),
        Param("inference_pacing", "main.py / biogen", "Inference Pacing",
            "AetherCortex --inference-pacing (default 0.01)",
            0.0f, 1.0f, false, { inferencePacing }, { inferencePacing = it }),
        Param("autoregress_cycles", "main.py / biogen", "Autoregress Cycles",
            "AetherCortex --autoregress-cycles (default 10)",
            0.0f, 100.0f, true, { autoregressCycles.toFloat() }, { autoregressCycles = it.toInt() }),
        Param("autoregress_pacing", "main.py / biogen", "Autoregress Pacing",
            "AetherCortex --autoregress-pacing (default 0.005)",
            0.0f, 1.0f, false, { autoregressPacing }, { autoregressPacing = it }),
        Param("hallucination_frames", "main.py / biogen", "Hallucination Frames",
            "AetherCortex --hallucination-frames (default 20)",
            0.0f, 200.0f, true, { hallucinationFrames.toFloat() }, { hallucinationFrames = it.toInt() }),
        Param("hallucination_pacing", "main.py / biogen", "Hallucination Pacing",
            "AetherCortex --hallucination-pacing (default 0.005)",
            0.0f, 1.0f, false, { hallucinationPacing }, { hallucinationPacing = it }),
        Param("deep_dream_steps", "main.py / biogen", "Deep Dream Steps",
            "AetherCortex --deep-dream-steps (default 300)",
            0.0f, 3000.0f, true, { deepDreamSteps.toFloat() }, { deepDreamSteps = it.toInt() }),
        Param("deep_dream_stream_interval", "main.py / biogen", "Deep Dream Stream Interval",
            "AetherCortex --deep-dream-stream-interval (default 5)",
            0.0f, 50.0f, true, { deepDreamStreamInterval.toFloat() }, { deepDreamStreamInterval = it.toInt() }),
        Param("deep_dream_pacing", "main.py / biogen", "Deep Dream Pacing",
            "AetherCortex --deep-dream-pacing (default 0.002)",
            0.0f, 1.0f, false, { deepDreamPacing }, { deepDreamPacing = it }),
        Param("saccadic_canvas_size", "main.py / biogen", "Saccadic Canvas Size",
            "AetherCortex --saccadic-canvas-size (default 256)",
            0.0f, 2560.0f, true, { saccadicCanvasSize.toFloat() }, { saccadicCanvasSize = it.toInt() }),
        Param("saccadic_cycles", "main.py / biogen", "Saccadic Cycles",
            "AetherCortex --saccadic-cycles (default 15)",
            0.0f, 150.0f, true, { saccadicCycles.toFloat() }, { saccadicCycles = it.toInt() }),
        Param("saccadic_center_offset", "main.py / biogen", "Saccadic Center Offset",
            "AetherCortex --saccadic-center-offset (default 64)",
            0.0f, 640.0f, true, { saccadicCenterOffset.toFloat() }, { saccadicCenterOffset = it.toInt() }),
        Param("saccadic_priming_cycles", "main.py / biogen", "Saccadic Priming Cycles",
            "AetherCortex --saccadic-priming-cycles (default 3)",
            0.0f, 30.0f, true, { saccadicPrimingCycles.toFloat() }, { saccadicPrimingCycles = it.toInt() }),
        Param("saccadic_pacing", "main.py / biogen", "Saccadic Pacing",
            "AetherCortex --saccadic-pacing (default 0.005)",
            0.0f, 1.0f, false, { saccadicPacing }, { saccadicPacing = it }),
        Param("saccadic_blend_old", "main.py / biogen", "Saccadic Blend Old",
            "AetherCortex --saccadic-blend-old (default 0.3)",
            0.0f, 3.0f, false, { saccadicBlendOld }, { saccadicBlendOld = it }),
        Param("saccadic_blend_new", "main.py / biogen", "Saccadic Blend New",
            "AetherCortex --saccadic-blend-new (default 0.7)",
            0.0f, 7.0f, false, { saccadicBlendNew }, { saccadicBlendNew = it }),
        Param("saccadic_motor_scale", "main.py / biogen", "Saccadic Motor Scale",
            "AetherCortex --saccadic-motor-scale (default 1.5)",
            0.0f, 15.0f, false, { saccadicMotorScale }, { saccadicMotorScale = it }),
        Param("saccadic_motor_offset", "main.py / biogen", "Saccadic Motor Offset",
            "AetherCortex --saccadic-motor-offset (default 0.75)",
            0.0f, 7.5f, false, { saccadicMotorOffset }, { saccadicMotorOffset = it }),
        Param("fovea_clip", "main.py / biogen", "Fovea Clip",
            "AetherCortex --fovea-clip (default 1.0)",
            0.0f, 10.0f, false, { foveaClip }, { foveaClip = it }),
        Param("dashboard_port", "Dashboard", "Dashboard Port",
            "AetherCortex --dashboard-port (default 5005)",
            0.0f, 50050.0f, true, { dashboardPort.toFloat() }, { dashboardPort = it.toInt() }),
        Param("sim_dt_ms", "Real time and real synapses", "Sim Dt Ms",
            "AetherCortex --sim-dt-ms (default 1.0)",
            0.0f, 10.0f, false, { simDtMs }, { simDtMs = it }),
        Param("nmda_saturation_per_ms", "Real time and real synapses", "Nmda Saturation Per Ms",
            "AetherCortex --nmda-saturation-per-ms (default 0.5)",
            0.0f, 5.0f, false, { nmdaSaturationPerMs }, { nmdaSaturationPerMs = it }),
        Param("ampa_tau_ms", "Real time and real synapses", "Ampa Tau Ms",
            "AetherCortex --ampa-tau-ms (default 2.0)",
            0.0f, 20.0f, false, { ampaTauMs }, { ampaTauMs = it }),
        Param("nmda_tau_rise_ms", "Real time and real synapses", "Nmda Tau Rise Ms",
            "AetherCortex --nmda-tau-rise-ms (default 2.0)",
            0.0f, 20.0f, false, { nmdaTauRiseMs }, { nmdaTauRiseMs = it }),
        Param("nmda_tau_decay_ms", "Real time and real synapses", "Nmda Tau Decay Ms",
            "AetherCortex --nmda-tau-decay-ms (default 100.0)",
            0.0f, 1000.0f, false, { nmdaTauDecayMs }, { nmdaTauDecayMs = it }),
        Param("gaba_a_tau_ms", "Real time and real synapses", "Gaba A Tau Ms",
            "AetherCortex --gaba-a-tau-ms (default 6.0)",
            0.0f, 60.0f, false, { gabaATauMs }, { gabaATauMs = it }),
        Param("gaba_a_dend_tau_ms", "Real time and real synapses", "Gaba A Dend Tau Ms",
            "AetherCortex --gaba-a-dend-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { gabaADendTauMs }, { gabaADendTauMs = it }),
        Param("gaba_b_tau_rise_ms", "Real time and real synapses", "Gaba B Tau Rise Ms",
            "AetherCortex --gaba-b-tau-rise-ms (default 40.0)",
            0.0f, 400.0f, false, { gabaBTauRiseMs }, { gabaBTauRiseMs = it }),
        Param("gaba_b_tau_decay_ms", "Real time and real synapses", "Gaba B Tau Decay Ms",
            "AetherCortex --gaba-b-tau-decay-ms (default 150.0)",
            0.0f, 1500.0f, false, { gabaBTauDecayMs }, { gabaBTauDecayMs = it }),
        Param("ampa_fraction", "Real time and real synapses", "Ampa Fraction",
            "AetherCortex --ampa-fraction (default 0.6)",
            0.0f, 6.0f, false, { ampaFraction }, { ampaFraction = it }),
        Param("gaba_a_fraction", "Real time and real synapses", "Gaba A Fraction",
            "AetherCortex --gaba-a-fraction (default 0.85)",
            0.0f, 8.5f, false, { gabaAFraction }, { gabaAFraction = it }),
        Param("nmda_mg_mm", "Real time and real synapses", "Nmda Mg Mm",
            "AetherCortex --nmda-mg-mm (default 1.0)",
            0.0f, 10.0f, false, { nmdaMgMm }, { nmdaMgMm = it }),
        Param("axon_velocity_long", "Real time and real synapses", "Axon Velocity Long",
            "AetherCortex --axon-velocity-long (default 5.0)",
            0.0f, 50.0f, false, { axonVelocityLong }, { axonVelocityLong = it }),
        Param("axon_velocity_local", "Real time and real synapses", "Axon Velocity Local",
            "AetherCortex --axon-velocity-local (default 1.0)",
            0.0f, 10.0f, false, { axonVelocityLocal }, { axonVelocityLocal = it }),
        Param("synaptic_delay_ms", "Real time and real synapses", "Synaptic Delay Ms",
            "AetherCortex --synaptic-delay-ms (default 0.5)",
            0.0f, 5.0f, false, { synapticDelayMs }, { synapticDelayMs = it }),
        Param("max_delay_ms", "Real time and real synapses", "Max Delay Ms",
            "AetherCortex --max-delay-ms (default 48.0)",
            0.0f, 480.0f, false, { maxDelayMs }, { maxDelayMs = it }),
        Param("delay_classes", "Real time and real synapses", "Delay Classes",
            "AetherCortex --delay-classes (default 4)",
            0.0f, 40.0f, true, { delayClasses.toFloat() }, { delayClasses = it.toInt() }),
        Param("interneuron_ratio", "Cortical microcircuit", "Interneuron Ratio",
            "AetherCortex --interneuron-ratio (default 0.25)",
            0.0f, 2.5f, false, { interneuronRatio }, { interneuronRatio = it }),
        Param("mc_ee_total", "Cortical microcircuit", "Mc Ee Total",
            "AetherCortex --mc-ee-total (default 3.0)",
            0.0f, 30.0f, false, { mcEeTotal }, { mcEeTotal = it }),
        Param("mc_ei_total", "Cortical microcircuit", "Mc Ei Total",
            "AetherCortex --mc-ei-total (default 21.4)",
            0.0f, 214.0f, false, { mcEiTotal }, { mcEiTotal = it }),
        Param("mc_ie_total", "Cortical microcircuit", "Mc Ie Total",
            "AetherCortex --mc-ie-total (default 10.3)",
            0.0f, 103.0f, false, { mcIeTotal }, { mcIeTotal = it }),
        Param("mc_ii_total", "Cortical microcircuit", "Mc Ii Total",
            "AetherCortex --mc-ii-total (default 0.5)",
            0.0f, 5.0f, false, { mcIiTotal }, { mcIiTotal = it }),
        Param("mc_ff_i_total", "Cortical microcircuit", "Mc Ff I Total",
            "AetherCortex --mc-ff-i-total (default 0.9)",
            0.0f, 9.0f, false, { mcFfITotal }, { mcFfITotal = it }),
        Param("mc_vip_i_total", "Cortical microcircuit", "Mc Vip I Total",
            "AetherCortex --mc-vip-i-total (default 4.0)",
            0.0f, 40.0f, false, { mcVipITotal }, { mcVipITotal = it }),
        Param("mc_e_bias", "Cortical microcircuit", "Mc E Bias",
            "AetherCortex --mc-e-bias (default 0.078)",
            0.0f, 1.0f, false, { mcEBias }, { mcEBias = it }),
        Param("mc_pv_bias", "Cortical microcircuit", "Mc Pv Bias",
            "AetherCortex --mc-pv-bias (default 0.021)",
            0.0f, 1.0f, false, { mcPvBias }, { mcPvBias = it }),
        Param("mc_sst_bias", "Cortical microcircuit", "Mc Sst Bias",
            "AetherCortex --mc-sst-bias (default 0.016)",
            0.0f, 1.0f, false, { mcSstBias }, { mcSstBias = it }),
        Param("mc_vip_bias", "Cortical microcircuit", "Mc Vip Bias",
            "AetherCortex --mc-vip-bias (default 0.016)",
            0.0f, 1.0f, false, { mcVipBias }, { mcVipBias = it }),
        Param("att_vip_gain", "Cortical microcircuit", "Att Vip Gain",
            "AetherCortex --att-vip-gain (default 0.12)",
            0.0f, 1.2f, false, { attVipGain }, { attVipGain = it }),
        Param("nicotinic_vip_gain", "Cortical microcircuit", "Nicotinic Vip Gain",
            "AetherCortex --nicotinic-vip-gain (default 1.0)",
            0.0f, 10.0f, false, { nicotinicVipGain }, { nicotinicVipGain = it }),
        Param("mc_feedback_gain", "Cortical microcircuit", "Mc Feedback Gain",
            "AetherCortex --mc-feedback-gain (default 0.05)",
            0.0f, 1.0f, false, { mcFeedbackGain }, { mcFeedbackGain = it }),
        Param("gamma_band_low_hz", "Cortical microcircuit", "Gamma Band Low Hz",
            "AetherCortex --gamma-band-low-hz (default 20.0)",
            0.0f, 200.0f, false, { gammaBandLowHz }, { gammaBandLowHz = it }),
        Param("gamma_band_high_hz", "Cortical microcircuit", "Gamma Band High Hz",
            "AetherCortex --gamma-band-high-hz (default 100.0)",
            0.0f, 1000.0f, false, { gammaBandHighHz }, { gammaBandHighHz = it }),
        Param("gamma_measure_min_ms", "Cortical microcircuit", "Gamma Measure Min Ms",
            "AetherCortex --gamma-measure-min-ms (default 150.0)",
            0.0f, 1500.0f, false, { gammaMeasureMinMs }, { gammaMeasureMinMs = it }),
        Param("gamma_measure_min_power", "Cortical microcircuit", "Gamma Measure Min Power",
            "AetherCortex --gamma-measure-min-power (default 8.0)",
            0.0f, 80.0f, false, { gammaMeasureMinPower }, { gammaMeasureMinPower = it }),
        Param("dend_tau_ms", "Dendrites", "Dend Tau Ms",
            "AetherCortex --dend-tau-ms (default 7.0)",
            0.0f, 70.0f, false, { dendTauMs }, { dendTauMs = it }),
        Param("dend_g_s", "Dendrites", "Dend G S",
            "AetherCortex --dend-g-s (default 2.81)",
            0.0f, 28.1f, false, { dendGS }, { dendGS = it }),
        Param("dend_g_d", "Dendrites", "Dend G D",
            "AetherCortex --dend-g-d (default 2.47)",
            0.0f, 24.700000000000003f, false, { dendGD }, { dendGD = it }),
        Param("dend_c_bap", "Dendrites", "Dend C Bap",
            "AetherCortex --dend-c-bap (default 5.35)",
            0.0f, 53.5f, false, { dendCBap }, { dendCBap = it }),
        Param("dend_e_d", "Dendrites", "Dend E D",
            "AetherCortex --dend-e-d (default 1.6)",
            0.0f, 16.0f, false, { dendED }, { dendED = it }),
        Param("dend_d_d", "Dendrites", "Dend D D",
            "AetherCortex --dend-d-d (default 0.3)",
            0.0f, 3.0f, false, { dendDD }, { dendDD = it }),
        Param("dend_a_wd", "Dendrites", "Dend A Wd",
            "AetherCortex --dend-a-wd (default -0.535)",
            -5.3500000000000005f, 1.0f, false, { dendAWd }, { dendAWd = it }),
        Param("dend_tau_wd_ms", "Dendrites", "Dend Tau Wd Ms",
            "AetherCortex --dend-tau-wd-ms (default 30.0)",
            0.0f, 300.0f, false, { dendTauWdMs }, { dendTauWdMs = it }),
        Param("dend_bap_ms", "Dendrites", "Dend Bap Ms",
            "AetherCortex --dend-bap-ms (default 2.0)",
            0.0f, 20.0f, false, { dendBapMs }, { dendBapMs = it }),
        Param("burst_isi_ms", "Dendrites", "Burst Isi Ms",
            "AetherCortex --burst-isi-ms (default 16.0)",
            0.0f, 160.0f, false, { burstIsiMs }, { burstIsiMs = it }),
        Param("mc_sst_tuft_gain", "Dendrites", "Mc Sst Tuft Gain",
            "AetherCortex --mc-sst-tuft-gain (default 1.0)",
            0.0f, 10.0f, false, { mcSstTuftGain }, { mcSstTuftGain = it }),
        Param("bdsp_rate", "Dendrites", "Bdsp Rate",
            "AetherCortex --bdsp-rate (default 0.002)",
            0.0f, 1.0f, false, { bdspRate }, { bdspRate = it }),
        Param("bdsp_tau_pre_ms", "Dendrites", "Bdsp Tau Pre Ms",
            "AetherCortex --bdsp-tau-pre-ms (default 20.0)",
            0.0f, 200.0f, false, { bdspTauPreMs }, { bdspTauPreMs = it }),
        Param("bdsp_tau_avg_ms", "Dendrites", "Bdsp Tau Avg Ms",
            "AetherCortex --bdsp-tau-avg-ms (default 2000.0)",
            0.0f, 20000.0f, false, { bdspTauAvgMs }, { bdspTauAvgMs = it }),
        Param("bdsp_p_init", "Dendrites", "Bdsp P Init",
            "AetherCortex --bdsp-p-init (default 0.2)",
            0.0f, 2.0f, false, { bdspPInit }, { bdspPInit = it }),
        Param("plasticity_rate", "Synaptic plasticity", "Plasticity Rate",
            "AetherCortex --plasticity-rate (default 0.05)",
            0.0f, 1.0f, false, { plasticityRate }, { plasticityRate = it }),
        Param("plasticity_w_ref", "Synaptic plasticity", "Plasticity W Ref",
            "AetherCortex --plasticity-w-ref (default 0.1)",
            0.0f, 1.0f, false, { plasticityWRef }, { plasticityWRef = it }),
        Param("eligibility_tau_ms", "Synaptic plasticity", "Eligibility Tau Ms",
            "AetherCortex --eligibility-tau-ms (default 1000.0)",
            0.0f, 10000.0f, false, { eligibilityTauMs }, { eligibilityTauMs = it }),
        Param("bcm_target_hz", "Synaptic plasticity", "Bcm Target Hz",
            "AetherCortex --bcm-target-hz (default 5.0)",
            0.0f, 50.0f, false, { bcmTargetHz }, { bcmTargetHz = it }),
        Param("bcm_tau_ms", "Synaptic plasticity", "Bcm Tau Ms",
            "AetherCortex --bcm-tau-ms (default 10000.0)",
            0.0f, 100000.0f, false, { bcmTauMs }, { bcmTauMs = it }),
        Param("early_ltp_tau_ms", "Synaptic plasticity", "Early Ltp Tau Ms",
            "AetherCortex --early-ltp-tau-ms (default 5400000.0)",
            0.0f, 54000000.0f, false, { earlyLtpTauMs }, { earlyLtpTauMs = it }),
        Param("tag_threshold", "Synaptic plasticity", "Tag Threshold",
            "AetherCortex --tag-threshold (default 0.3)",
            0.0f, 3.0f, false, { tagThreshold }, { tagThreshold = it }),
        Param("prp_tau_ms", "Synaptic plasticity", "Prp Tau Ms",
            "AetherCortex --prp-tau-ms (default 3600000.0)",
            0.0f, 36000000.0f, false, { prpTauMs }, { prpTauMs = it }),
        Param("capture_rate_per_ms", "Synaptic plasticity", "Capture Rate Per Ms",
            "AetherCortex --capture-rate-per-ms (default 1.6666666666666667e-06)",
            0.0f, 1.0f, false, { captureRatePerMs }, { captureRatePerMs = it }),
        Param("prp_da_threshold", "Synaptic plasticity", "Prp Da Threshold",
            "AetherCortex --prp-da-threshold (default 0.3)",
            0.0f, 3.0f, false, { prpDaThreshold }, { prpDaThreshold = it }),
        Param("prp_ne_threshold", "Synaptic plasticity", "Prp Ne Threshold",
            "AetherCortex --prp-ne-threshold (default 0.5)",
            0.0f, 5.0f, false, { prpNeThreshold }, { prpNeThreshold = it }),
        Param("sleep_consolidation_hours", "Synaptic plasticity", "Sleep Consolidation Hours",
            "AetherCortex --sleep-consolidation-hours (default 8.0)",
            0.0f, 80.0f, false, { sleepConsolidationHours }, { sleepConsolidationHours = it }),
        Param("istdp_tau_ms", "Synaptic plasticity", "Istdp Tau Ms",
            "AetherCortex --istdp-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { istdpTauMs }, { istdpTauMs = it }),
        Param("istdp_target_hz", "Synaptic plasticity", "Istdp Target Hz",
            "AetherCortex --istdp-target-hz (default 5.0)",
            0.0f, 50.0f, false, { istdpTargetHz }, { istdpTargetHz = it }),
        Param("istdp_rate", "Synaptic plasticity", "Istdp Rate",
            "AetherCortex --istdp-rate (default 0.01)",
            0.0f, 1.0f, false, { istdpRate }, { istdpRate = it }),
        Param("synaptic_scaling_rate", "Synaptic plasticity", "Synaptic Scaling Rate",
            "AetherCortex --synaptic-scaling-rate (default 0.001)",
            0.0f, 1.0f, false, { synapticScalingRate }, { synapticScalingRate = it }),
        Param("nm_hub_mean_rate", "Neuromodulation and attention", "Nm Hub Mean Rate",
            "AetherCortex --nm-hub-mean-rate (default 0.05)",
            0.0f, 1.0f, false, { nmHubMeanRate }, { nmHubMeanRate = it }),
        Param("nm_surprise_rate", "Neuromodulation and attention", "Nm Surprise Rate",
            "AetherCortex --nm-surprise-rate (default 0.05)",
            0.0f, 1.0f, false, { nmSurpriseRate }, { nmSurpriseRate = it }),
        Param("nm_surprise_var_init", "Neuromodulation and attention", "Nm Surprise Var Init",
            "AetherCortex --nm-surprise-var-init (default 0.01)",
            0.0f, 1.0f, false, { nmSurpriseVarInit }, { nmSurpriseVarInit = it }),
        Param("nm_surprise_var_floor", "Neuromodulation and attention", "Nm Surprise Var Floor",
            "AetherCortex --nm-surprise-var-floor (default 0.0001)",
            0.0f, 1.0f, false, { nmSurpriseVarFloor }, { nmSurpriseVarFloor = it }),
        Param("nm_expert_count", "Neuromodulation and attention", "Nm Expert Count",
            "AetherCortex --nm-expert-count (default 8)",
            0.0f, 80.0f, true, { nmExpertCount.toFloat() }, { nmExpertCount = it.toInt() }),
        Param("ach_base", "Neuromodulation and attention", "Ach Base",
            "AetherCortex --ach-base (default 0.3)",
            0.0f, 3.0f, false, { achBase }, { achBase = it }),
        Param("ach_uncertainty_gain", "Neuromodulation and attention", "Ach Uncertainty Gain",
            "AetherCortex --ach-uncertainty-gain (default 4.0)",
            0.0f, 40.0f, false, { achUncertaintyGain }, { achUncertaintyGain = it }),
        Param("ach_listen_bonus", "Neuromodulation and attention", "Ach Listen Bonus",
            "AetherCortex --ach-listen-bonus (default 0.2)",
            0.0f, 2.0f, false, { achListenBonus }, { achListenBonus = it }),
        Param("ach_rate", "Neuromodulation and attention", "Ach Rate",
            "AetherCortex --ach-rate (default 0.2)",
            0.0f, 2.0f, false, { achRate }, { achRate = it }),
        Param("ach_afferent_gain", "Neuromodulation and attention", "Ach Afferent Gain",
            "AetherCortex --ach-afferent-gain (default 0.3)",
            0.0f, 3.0f, false, { achAfferentGain }, { achAfferentGain = it }),
        Param("ach_recurrent_suppression", "Neuromodulation and attention", "Ach Recurrent Suppression",
            "AetherCortex --ach-recurrent-suppression (default 0.5)",
            0.0f, 5.0f, false, { achRecurrentSuppression }, { achRecurrentSuppression = it }),
        Param("ach_feedback_suppression", "Neuromodulation and attention", "Ach Feedback Suppression",
            "AetherCortex --ach-feedback-suppression (default 0.5)",
            0.0f, 5.0f, false, { achFeedbackSuppression }, { achFeedbackSuppression = it }),
        Param("ach_attention_gain", "Neuromodulation and attention", "Ach Attention Gain",
            "AetherCortex --ach-attention-gain (default 0.5)",
            0.0f, 5.0f, false, { achAttentionGain }, { achAttentionGain = it }),
        Param("ach_learning_gain", "Neuromodulation and attention", "Ach Learning Gain",
            "AetherCortex --ach-learning-gain (default 0.5)",
            0.0f, 5.0f, false, { achLearningGain }, { achLearningGain = it }),
        Param("ach_encoding_gain", "Neuromodulation and attention", "Ach Encoding Gain",
            "AetherCortex --ach-encoding-gain (default 0.5)",
            0.0f, 5.0f, false, { achEncodingGain }, { achEncodingGain = it }),
        Param("ne_tonic_base", "Neuromodulation and attention", "Ne Tonic Base",
            "AetherCortex --ne-tonic-base (default 0.5)",
            0.0f, 5.0f, false, { neTonicBase }, { neTonicBase = it }),
        Param("ne_utility_gain", "Neuromodulation and attention", "Ne Utility Gain",
            "AetherCortex --ne-utility-gain (default 4.0)",
            0.0f, 40.0f, false, { neUtilityGain }, { neUtilityGain = it }),
        Param("ne_tonic_rate", "Neuromodulation and attention", "Ne Tonic Rate",
            "AetherCortex --ne-tonic-rate (default 0.1)",
            0.0f, 1.0f, false, { neTonicRate }, { neTonicRate = it }),
        Param("ne_utility_fast", "Neuromodulation and attention", "Ne Utility Fast",
            "AetherCortex --ne-utility-fast (default 0.3)",
            0.0f, 3.0f, false, { neUtilityFast }, { neUtilityFast = it }),
        Param("ne_utility_slow", "Neuromodulation and attention", "Ne Utility Slow",
            "AetherCortex --ne-utility-slow (default 0.02)",
            0.0f, 1.0f, false, { neUtilitySlow }, { neUtilitySlow = it }),
        Param("ne_phasic_z", "Neuromodulation and attention", "Ne Phasic Z",
            "AetherCortex --ne-phasic-z (default 1.5)",
            0.0f, 15.0f, false, { nePhasicZ }, { nePhasicZ = it }),
        Param("ne_phasic_gain", "Neuromodulation and attention", "Ne Phasic Gain",
            "AetherCortex --ne-phasic-gain (default 1.0)",
            0.0f, 10.0f, false, { nePhasicGain }, { nePhasicGain = it }),
        Param("ne_phasic_decay", "Neuromodulation and attention", "Ne Phasic Decay",
            "AetherCortex --ne-phasic-decay (default 0.6)",
            0.0f, 6.0f, false, { nePhasicDecay }, { nePhasicDecay = it }),
        Param("ne_gain", "Neuromodulation and attention", "Ne Gain",
            "AetherCortex --ne-gain (default 0.3)",
            0.0f, 3.0f, false, { neGain }, { neGain = it }),
        Param("ne_explore_noise", "Neuromodulation and attention", "Ne Explore Noise",
            "AetherCortex --ne-explore-noise (default 1.0)",
            0.0f, 10.0f, false, { neExploreNoise }, { neExploreNoise = it }),
        Param("ne_learning_gain", "Neuromodulation and attention", "Ne Learning Gain",
            "AetherCortex --ne-learning-gain (default 0.5)",
            0.0f, 5.0f, false, { neLearningGain }, { neLearningGain = it }),
        Param("ne_reset_threshold", "Neuromodulation and attention", "Ne Reset Threshold",
            "AetherCortex --ne-reset-threshold (default 0.5)",
            0.0f, 5.0f, false, { neResetThreshold }, { neResetThreshold = it }),
        Param("ne_reset_depth", "Neuromodulation and attention", "Ne Reset Depth",
            "AetherCortex --ne-reset-depth (default 0.7)",
            0.0f, 7.0f, false, { neResetDepth }, { neResetDepth = it }),
        Param("da_value_rate", "Neuromodulation and attention", "Da Value Rate",
            "AetherCortex --da-value-rate (default 0.05)",
            0.0f, 1.0f, false, { daValueRate }, { daValueRate = it }),
        Param("da_value_decay", "Neuromodulation and attention", "Da Value Decay",
            "AetherCortex --da-value-decay (default 0.001)",
            0.0f, 1.0f, false, { daValueDecay }, { daValueDecay = it }),
        Param("da_alert_gain", "Neuromodulation and attention", "Da Alert Gain",
            "AetherCortex --da-alert-gain (default 0.5)",
            0.0f, 5.0f, false, { daAlertGain }, { daAlertGain = it }),
        Param("att_topdown_gain", "Neuromodulation and attention", "Att Topdown Gain",
            "AetherCortex --att-topdown-gain (default 0.5)",
            0.0f, 5.0f, false, { attTopdownGain }, { attTopdownGain = it }),
        Param("att_salience_gain", "Neuromodulation and attention", "Att Salience Gain",
            "AetherCortex --att-salience-gain (default 0.3)",
            0.0f, 3.0f, false, { attSalienceGain }, { attSalienceGain = it }),
        Param("att_value_gain", "Neuromodulation and attention", "Att Value Gain",
            "AetherCortex --att-value-gain (default 0.3)",
            0.0f, 3.0f, false, { attValueGain }, { attValueGain = it }),
        Param("att_norm_sigma", "Neuromodulation and attention", "Att Norm Sigma",
            "AetherCortex --att-norm-sigma (default 0.05)",
            0.0f, 1.0f, false, { attNormSigma }, { attNormSigma = it }),
        Param("trn_inhibition", "Neuromodulation and attention", "Trn Inhibition",
            "AetherCortex --trn-inhibition (default 0.4)",
            0.0f, 4.0f, false, { trnInhibition }, { trnInhibition = it }),
        Param("trn_temperature", "Neuromodulation and attention", "Trn Temperature",
            "AetherCortex --trn-temperature (default 0.1)",
            0.0f, 1.0f, false, { trnTemperature }, { trnTemperature = it }),
        Param("trn_relevance_rate", "Neuromodulation and attention", "Trn Relevance Rate",
            "AetherCortex --trn-relevance-rate (default 0.1)",
            0.0f, 1.0f, false, { trnRelevanceRate }, { trnRelevanceRate = it }),
        Param("apical_gain", "Neuromodulation and attention", "Apical Gain",
            "AetherCortex --apical-gain (default 0.5)",
            0.0f, 5.0f, false, { apicalGain }, { apicalGain = it }),
        Param("router_t_min", "Neuromodulation and attention", "Router T Min",
            "AetherCortex --router-t-min (default 0.05)",
            0.0f, 1.0f, false, { routerTMin }, { routerTMin = it }),
        Param("router_t_max", "Neuromodulation and attention", "Router T Max",
            "AetherCortex --router-t-max (default 0.5)",
            0.0f, 5.0f, false, { routerTMax }, { routerTMax = it }),
        Param("router_amplify", "Neuromodulation and attention", "Router Amplify",
            "AetherCortex --router-amplify (default 0.5)",
            0.0f, 5.0f, false, { routerAmplify }, { routerAmplify = it }),
        Param("router_floor", "Neuromodulation and attention", "Router Floor",
            "AetherCortex --router-floor (default 0.25)",
            0.0f, 2.5f, false, { routerFloor }, { routerFloor = it }),
        Param("router_update_base", "Neuromodulation and attention", "Router Update Base",
            "AetherCortex --router-update-base (default 0.3)",
            0.0f, 3.0f, false, { routerUpdateBase }, { routerUpdateBase = it }),
        Param("router_da_update", "Neuromodulation and attention", "Router Da Update",
            "AetherCortex --router-da-update (default 0.5)",
            0.0f, 5.0f, false, { routerDaUpdate }, { routerDaUpdate = it }),
        Param("router_usage_rate", "Neuromodulation and attention", "Router Usage Rate",
            "AetherCortex --router-usage-rate (default 0.05)",
            0.0f, 1.0f, false, { routerUsageRate }, { routerUsageRate = it }),
        Param("router_balance_rate", "Neuromodulation and attention", "Router Balance Rate",
            "AetherCortex --router-balance-rate (default 0.01)",
            0.0f, 1.0f, false, { routerBalanceRate }, { routerBalanceRate = it }),
        Param("kd_nicotinic", "Neuromodulation and attention", "Kd Nicotinic",
            "AetherCortex --kd-nicotinic (default 0.5)",
            0.0f, 5.0f, false, { kdNicotinic }, { kdNicotinic = it }),
        Param("kd_m1", "Neuromodulation and attention", "Kd M1",
            "AetherCortex --kd-m1 (default 0.5)",
            0.0f, 5.0f, false, { kdM1 }, { kdM1 = it }),
    )

    private fun params2(): List<Param> = listOf(
        Param("kd_m2", "Neuromodulation and attention", "Kd M2",
            "AetherCortex --kd-m2 (default 0.3)",
            0.0f, 3.0f, false, { kdM2 }, { kdM2 = it }),
        Param("kd_a2a", "Neuromodulation and attention", "Kd A2A",
            "AetherCortex --kd-a2a (default 0.15)",
            0.0f, 1.5f, false, { kdA2A }, { kdA2A = it }),
        Param("kd_a1", "Neuromodulation and attention", "Kd A1",
            "AetherCortex --kd-a1 (default 1.0)",
            0.0f, 10.0f, false, { kdA1 }, { kdA1 = it }),
        Param("kd_beta", "Neuromodulation and attention", "Kd Beta",
            "AetherCortex --kd-beta (default 0.6)",
            0.0f, 6.0f, false, { kdBeta }, { kdBeta = it }),
        Param("kd_d1", "Neuromodulation and attention", "Kd D1",
            "AetherCortex --kd-d1 (default 0.8)",
            0.0f, 8.0f, false, { kdD1 }, { kdD1 = it }),
        Param("kd_d2", "Neuromodulation and attention", "Kd D2",
            "AetherCortex --kd-d2 (default 0.2)",
            0.0f, 2.0f, false, { kdD2 }, { kdD2 = it }),
        Param("kd_5ht1a", "Neuromodulation and attention", "Kd 5Ht1A",
            "AetherCortex --kd-5ht1a (default 0.2)",
            0.0f, 2.0f, false, { kd5Ht1A }, { kd5Ht1A = it }),
        Param("kd_5ht2a", "Neuromodulation and attention", "Kd 5Ht2A",
            "AetherCortex --kd-5ht2a (default 1.0)",
            0.0f, 10.0f, false, { kd5Ht2A }, { kd5Ht2A = it }),
        Param("ne_a2a_wm", "Neuromodulation and attention", "Ne A2A Wm",
            "AetherCortex --ne-a2a-wm (default 0.3)",
            0.0f, 3.0f, false, { neA2AWm }, { neA2AWm = it }),
        Param("ne_a1_wm", "Neuromodulation and attention", "Ne A1 Wm",
            "AetherCortex --ne-a1-wm (default 0.4)",
            0.0f, 4.0f, false, { neA1Wm }, { neA1Wm = it }),
        Param("d1_stability", "Neuromodulation and attention", "D1 Stability",
            "AetherCortex --d1-stability (default 0.4)",
            0.0f, 4.0f, false, { d1Stability }, { d1Stability = it }),
        Param("sero_base", "Neuromodulation and attention", "Sero Base",
            "AetherCortex --sero-base (default 0.5)",
            0.0f, 5.0f, false, { seroBase }, { seroBase = it }),
        Param("sero_reward_gain", "Neuromodulation and attention", "Sero Reward Gain",
            "AetherCortex --sero-reward-gain (default 1.0)",
            0.0f, 10.0f, false, { seroRewardGain }, { seroRewardGain = it }),
        Param("sero_rate", "Neuromodulation and attention", "Sero Rate",
            "AetherCortex --sero-rate (default 0.05)",
            0.0f, 1.0f, false, { seroRate }, { seroRate = it }),
        Param("sero_phasic_gain", "Neuromodulation and attention", "Sero Phasic Gain",
            "AetherCortex --sero-phasic-gain (default 1.0)",
            0.0f, 10.0f, false, { seroPhasicGain }, { seroPhasicGain = it }),
        Param("sero_patience", "Neuromodulation and attention", "Sero Patience",
            "AetherCortex --sero-patience (default 0.5)",
            0.0f, 5.0f, false, { seroPatience }, { seroPatience = it }),
        Param("sero_reset_damp", "Neuromodulation and attention", "Sero Reset Damp",
            "AetherCortex --sero-reset-damp (default 0.5)",
            0.0f, 5.0f, false, { seroResetDamp }, { seroResetDamp = it }),
        Param("sero_2a_plasticity", "Neuromodulation and attention", "Sero 2A Plasticity",
            "AetherCortex --sero-2a-plasticity (default 0.3)",
            0.0f, 3.0f, false, { sero2APlasticity }, { sero2APlasticity = it }),
        Param("sero_aversive_gain", "Neuromodulation and attention", "Sero Aversive Gain",
            "AetherCortex --sero-aversive-gain (default 1.0)",
            0.0f, 10.0f, false, { seroAversiveGain }, { seroAversiveGain = it }),
        Param("sero_discount", "Neuromodulation and attention", "Sero Discount",
            "AetherCortex --sero-discount (default 0.5)",
            0.0f, 5.0f, false, { seroDiscount }, { seroDiscount = it }),
        Param("sero_2a_dmn", "Neuromodulation and attention", "Sero 2A Dmn",
            "AetherCortex --sero-2a-dmn (default 0.2)",
            0.0f, 2.0f, false, { sero2ADmn }, { sero2ADmn = it }),
        Param("nm_dt_ms", "Neuromodulation and attention", "Nm Dt Ms",
            "AetherCortex --nm-dt-ms (default 1.0)",
            0.0f, 10.0f, false, { nmDtMs }, { nmDtMs = it }),
        Param("theta_hz", "Neuromodulation and attention", "Theta Hz",
            "AetherCortex --theta-hz (default 6.0)",
            0.0f, 60.0f, false, { thetaHz }, { thetaHz = it }),
        Param("gamma_hz", "Neuromodulation and attention", "Gamma Hz",
            "AetherCortex --gamma-hz (default 40.0)",
            0.0f, 400.0f, false, { gammaHz }, { gammaHz = it }),
        Param("alpha_hz", "Neuromodulation and attention", "Alpha Hz",
            "AetherCortex --alpha-hz (default 10.0)",
            0.0f, 100.0f, false, { alphaHz }, { alphaHz = it }),
        Param("theta_depth", "Neuromodulation and attention", "Theta Depth",
            "AetherCortex --theta-depth (default 0.3)",
            0.0f, 3.0f, false, { thetaDepth }, { thetaDepth = it }),
        Param("gamma_depth", "Neuromodulation and attention", "Gamma Depth",
            "AetherCortex --gamma-depth (default 0.2)",
            0.0f, 2.0f, false, { gammaDepth }, { gammaDepth = it }),
        Param("ctc_gain", "Neuromodulation and attention", "Ctc Gain",
            "AetherCortex --ctc-gain (default 0.3)",
            0.0f, 3.0f, false, { ctcGain }, { ctcGain = it }),
        Param("entrain_rate", "Neuromodulation and attention", "Entrain Rate",
            "AetherCortex --entrain-rate (default 0.2)",
            0.0f, 2.0f, false, { entrainRate }, { entrainRate = it }),
        Param("alpha_depth", "Neuromodulation and attention", "Alpha Depth",
            "AetherCortex --alpha-depth (default 0.5)",
            0.0f, 5.0f, false, { alphaDepth }, { alphaDepth = it }),
        Param("tg_depth", "Neuromodulation and attention", "Tg Depth",
            "AetherCortex --tg-depth (default 0.3)",
            0.0f, 3.0f, false, { tgDepth }, { tgDepth = it }),
        Param("sal_baseline", "Neuromodulation and attention", "Sal Baseline",
            "AetherCortex --sal-baseline (default 0.5)",
            0.0f, 5.0f, false, { salBaseline }, { salBaseline = it }),
        Param("sal_event_gain", "Neuromodulation and attention", "Sal Event Gain",
            "AetherCortex --sal-event-gain (default 0.8)",
            0.0f, 8.0f, false, { salEventGain }, { salEventGain = it }),
        Param("sal_listen", "Neuromodulation and attention", "Sal Listen",
            "AetherCortex --sal-listen (default 0.3)",
            0.0f, 3.0f, false, { salListen }, { salListen = it }),
        Param("sal_rise", "Neuromodulation and attention", "Sal Rise",
            "AetherCortex --sal-rise (default 0.5)",
            0.0f, 5.0f, false, { salRise }, { salRise = it }),
        Param("sal_fall", "Neuromodulation and attention", "Sal Fall",
            "AetherCortex --sal-fall (default 0.05)",
            0.0f, 1.0f, false, { salFall }, { salFall = it }),
        Param("sal_afferent", "Neuromodulation and attention", "Sal Afferent",
            "AetherCortex --sal-afferent (default 0.3)",
            0.0f, 3.0f, false, { salAfferent }, { salAfferent = it }),
        Param("sal_recurrent", "Neuromodulation and attention", "Sal Recurrent",
            "AetherCortex --sal-recurrent (default 0.3)",
            0.0f, 3.0f, false, { salRecurrent }, { salRecurrent = it }),
        Param("sal_surprise", "Neuromodulation and attention", "Sal Surprise",
            "AetherCortex --sal-surprise (default 1.0)",
            0.0f, 10.0f, false, { salSurprise }, { salSurprise = it }),
        Param("sal_amygdala", "Neuromodulation and attention", "Sal Amygdala",
            "AetherCortex --sal-amygdala (default 0.5)",
            0.0f, 5.0f, false, { salAmygdala }, { salAmygdala = it }),
        Param("sal_ne", "Neuromodulation and attention", "Sal Ne",
            "AetherCortex --sal-ne (default 0.5)",
            0.0f, 5.0f, false, { salNe }, { salNe = it }),
        Param("loop_seed", "Thalamus", "Loop Seed",
            "AetherCortex --loop-seed (default 6)",
            0.0f, 60.0f, true, { loopSeed.toFloat() }, { loopSeed = it.toInt() }),
        Param("lgn_block", "Thalamus", "Lgn Block",
            "AetherCortex --lgn-block (default 8)",
            0.0f, 80.0f, true, { lgnBlock.toFloat() }, { lgnBlock = it.toInt() }),
        Param("mgn_band", "Thalamus", "Mgn Band",
            "AetherCortex --mgn-band (default 8)",
            0.0f, 80.0f, true, { mgnBand.toFloat() }, { mgnBand = it.toInt() }),
        Param("pulvinar_band", "Thalamus", "Pulvinar Band",
            "AetherCortex --pulvinar-band (default 8)",
            0.0f, 80.0f, true, { pulvinarBand.toFloat() }, { pulvinarBand = it.toInt() }),
        Param("trn_per_sector", "Thalamus", "Trn Per Sector",
            "AetherCortex --trn-per-sector (default 2)",
            0.0f, 20.0f, true, { trnPerSector.toFloat() }, { trnPerSector = it.toInt() }),
        Param("trn_attention_drive", "Thalamus", "Trn Attention Drive",
            "AetherCortex --trn-attention-drive (default 0.02)",
            0.0f, 1.0f, false, { trnAttentionDrive }, { trnAttentionDrive = it }),
        Param("tc_c", "Thalamus", "Tc C",
            "AetherCortex --tc-c (default 2.0)",
            0.0f, 20.0f, false, { tcC }, { tcC = it }),
        Param("tc_g_l", "Thalamus", "Tc G L",
            "AetherCortex --tc-g-l (default 0.035)",
            0.0f, 1.0f, false, { tcGL }, { tcGL = it }),
        Param("tc_e_l", "Thalamus", "Tc E L",
            "AetherCortex --tc-e-l (default -65.0)",
            -650.0f, 1.0f, false, { tcEL }, { tcEL = it }),
        Param("tc_g_t", "Thalamus", "Tc G T",
            "AetherCortex --tc-g-t (default 0.07)",
            0.0f, 1.0f, false, { tcGT }, { tcGT = it }),
        Param("tc_e_t", "Thalamus", "Tc E T",
            "AetherCortex --tc-e-t (default 120.0)",
            0.0f, 1200.0f, false, { tcET }, { tcET = it }),
        Param("tc_v_h", "Thalamus", "Tc V H",
            "AetherCortex --tc-v-h (default -60.0)",
            -600.0f, 1.0f, false, { tcVH }, { tcVH = it }),
        Param("tc_v_theta", "Thalamus", "Tc V Theta",
            "AetherCortex --tc-v-theta (default -35.0)",
            -350.0f, 1.0f, false, { tcVTheta }, { tcVTheta = it }),
        Param("tc_v_reset", "Thalamus", "Tc V Reset",
            "AetherCortex --tc-v-reset (default -50.0)",
            -500.0f, 1.0f, false, { tcVReset }, { tcVReset = it }),
        Param("tc_tau_h_minus", "Thalamus", "Tc Tau H Minus",
            "AetherCortex --tc-tau-h-minus (default 20.0)",
            0.0f, 200.0f, false, { tcTauHMinus }, { tcTauHMinus = it }),
        Param("tc_tau_h_plus", "Thalamus", "Tc Tau H Plus",
            "AetherCortex --tc-tau-h-plus (default 100.0)",
            0.0f, 1000.0f, false, { tcTauHPlus }, { tcTauHPlus = it }),
        Param("tc_g_h", "Thalamus", "Tc G H",
            "AetherCortex --tc-g-h (default 0.0126)",
            0.0f, 1.0f, false, { tcGH }, { tcGH = it }),
        Param("tc_e_h", "Thalamus", "Tc E H",
            "AetherCortex --tc-e-h (default -40.0)",
            -400.0f, 1.0f, false, { tcEH }, { tcEH = it }),
        Param("tc_v_r_half", "Thalamus", "Tc V R Half",
            "AetherCortex --tc-v-r-half (default -75.0)",
            -750.0f, 1.0f, false, { tcVRHalf }, { tcVRHalf = it }),
        Param("tc_k_r", "Thalamus", "Tc K R",
            "AetherCortex --tc-k-r (default 5.5)",
            0.0f, 55.0f, false, { tcKR }, { tcKR = it }),
        Param("tc_tau_r", "Thalamus", "Tc Tau R",
            "AetherCortex --tc-tau-r (default 1000.0)",
            0.0f, 10000.0f, false, { tcTauR }, { tcTauR = it }),
        Param("tc_ca_gain", "Thalamus", "Tc Ca Gain",
            "AetherCortex --tc-ca-gain (default 2.346)",
            0.0f, 23.46f, false, { tcCaGain }, { tcCaGain = it }),
        Param("tc_tau_ca", "Thalamus", "Tc Tau Ca",
            "AetherCortex --tc-tau-ca (default 8472.0)",
            0.0f, 84720.0f, false, { tcTauCa }, { tcTauCa = it }),
        Param("tc_ca_entry", "Thalamus", "Tc Ca Entry",
            "AetherCortex --tc-ca-entry (default 0.04)",
            0.0f, 1.0f, false, { tcCaEntry }, { tcCaEntry = it }),
        Param("tc_e_gaba_a", "Thalamus", "Tc E Gaba A",
            "AetherCortex --tc-e-gaba-a (default -80.0)",
            -800.0f, 1.0f, false, { tcEGabaA }, { tcEGabaA = it }),
        Param("tc_e_gaba_b", "Thalamus", "Tc E Gaba B",
            "AetherCortex --tc-e-gaba-b (default -95.0)",
            -950.0f, 1.0f, false, { tcEGabaB }, { tcEGabaB = it }),
        Param("trn_c", "Thalamus", "Trn C",
            "AetherCortex --trn-c (default 2.0)",
            0.0f, 20.0f, false, { trnC }, { trnC = it }),
        Param("trn_g_l", "Thalamus", "Trn G L",
            "AetherCortex --trn-g-l (default 0.035)",
            0.0f, 1.0f, false, { trnGL }, { trnGL = it }),
        Param("trn_e_l", "Thalamus", "Trn E L",
            "AetherCortex --trn-e-l (default -70.0)",
            -700.0f, 1.0f, false, { trnEL }, { trnEL = it }),
        Param("trn_g_t", "Thalamus", "Trn G T",
            "AetherCortex --trn-g-t (default 0.08)",
            0.0f, 1.0f, false, { trnGT }, { trnGT = it }),
        Param("trn_e_t", "Thalamus", "Trn E T",
            "AetherCortex --trn-e-t (default 120.0)",
            0.0f, 1200.0f, false, { trnET }, { trnET = it }),
        Param("trn_v_h", "Thalamus", "Trn V H",
            "AetherCortex --trn-v-h (default -65.0)",
            -650.0f, 1.0f, false, { trnVH }, { trnVH = it }),
        Param("trn_v_theta", "Thalamus", "Trn V Theta",
            "AetherCortex --trn-v-theta (default -40.0)",
            -400.0f, 1.0f, false, { trnVTheta }, { trnVTheta = it }),
        Param("trn_v_reset", "Thalamus", "Trn V Reset",
            "AetherCortex --trn-v-reset (default -50.0)",
            -500.0f, 1.0f, false, { trnVReset }, { trnVReset = it }),
        Param("trn_tau_h_minus", "Thalamus", "Trn Tau H Minus",
            "AetherCortex --trn-tau-h-minus (default 20.0)",
            0.0f, 200.0f, false, { trnTauHMinus }, { trnTauHMinus = it }),
        Param("trn_tau_h_plus", "Thalamus", "Trn Tau H Plus",
            "AetherCortex --trn-tau-h-plus (default 100.0)",
            0.0f, 1000.0f, false, { trnTauHPlus }, { trnTauHPlus = it }),
        Param("trn_e_gaba_a", "Thalamus", "Trn E Gaba A",
            "AetherCortex --trn-e-gaba-a (default -70.0)",
            -700.0f, 1.0f, false, { trnEGabaA }, { trnEGabaA = it }),
        Param("thal_e_ampa", "Thalamus", "Thal E Ampa",
            "AetherCortex --thal-e-ampa (default 0.0)",
            0.0f, 1.0f, false, { thalEAmpa }, { thalEAmpa = it }),
        Param("thal_ampa_tau_ms", "Thalamus", "Thal Ampa Tau Ms",
            "AetherCortex --thal-ampa-tau-ms (default 5.0)",
            0.0f, 50.0f, false, { thalAmpaTauMs }, { thalAmpaTauMs = it }),
        Param("thal_gaba_a_tau_ms", "Thalamus", "Thal Gaba A Tau Ms",
            "AetherCortex --thal-gaba-a-tau-ms (default 10.0)",
            0.0f, 100.0f, false, { thalGabaATauMs }, { thalGabaATauMs = it }),
        Param("thal_gaba_b_rise_ms", "Thalamus", "Thal Gaba B Rise Ms",
            "AetherCortex --thal-gaba-b-rise-ms (default 30.0)",
            0.0f, 300.0f, false, { thalGabaBRiseMs }, { thalGabaBRiseMs = it }),
        Param("thal_gaba_b_decay_ms", "Thalamus", "Thal Gaba B Decay Ms",
            "AetherCortex --thal-gaba-b-decay-ms (default 150.0)",
            0.0f, 1500.0f, false, { thalGabaBDecayMs }, { thalGabaBDecayMs = it }),
        Param("thal_gaba_b_kd", "Thalamus", "Thal Gaba B Kd",
            "AetherCortex --thal-gaba-b-kd (default 1.0)",
            0.0f, 10.0f, false, { thalGabaBKd }, { thalGabaBKd = it }),
        Param("thal_gaba_b_g", "Thalamus", "Thal Gaba B G",
            "AetherCortex --thal-gaba-b-g (default 0.01824)",
            0.0f, 1.0f, false, { thalGabaBG }, { thalGabaBG = it }),
        Param("thal_burst_h", "Thalamus", "Thal Burst H",
            "AetherCortex --thal-burst-h (default 0.1)",
            0.0f, 1.0f, false, { thalBurstH }, { thalBurstH = it }),
        Param("thal_driver_weight", "Thalamus", "Thal Driver Weight",
            "AetherCortex --thal-driver-weight (default 0.15)",
            0.0f, 1.5f, false, { thalDriverWeight }, { thalDriverWeight = it }),
        Param("thal_tc_trn", "Thalamus", "Thal Tc Trn",
            "AetherCortex --thal-tc-trn (default 0.09284)",
            0.0f, 1.0f, false, { thalTcTrn }, { thalTcTrn = it }),
        Param("thal_trn_tc_a", "Thalamus", "Thal Trn Tc A",
            "AetherCortex --thal-trn-tc-a (default 0.4412)",
            0.0f, 4.412f, false, { thalTrnTcA }, { thalTrnTcA = it }),
        Param("thal_trn_trn", "Thalamus", "Thal Trn Trn",
            "AetherCortex --thal-trn-trn (default 0.07395)",
            0.0f, 1.0f, false, { thalTrnTrn }, { thalTrnTrn = it }),
        Param("thal_l6_tc", "Thalamus", "Thal L6 Tc",
            "AetherCortex --thal-l6-tc (default 0.0003)",
            0.0f, 1.0f, false, { thalL6Tc }, { thalL6Tc = it }),
        Param("thal_l6_trn", "Thalamus", "Thal L6 Trn",
            "AetherCortex --thal-l6-trn (default 0.0006)",
            0.0f, 1.0f, false, { thalL6Trn }, { thalL6Trn = it }),
        Param("thal_bg_weight", "Thalamus", "Thal Bg Weight",
            "AetherCortex --thal-bg-weight (default 0.15)",
            0.0f, 1.5f, false, { thalBgWeight }, { thalBgWeight = it }),
        Param("thal_ach_tc", "Thalamus", "Thal Ach Tc",
            "AetherCortex --thal-ach-tc (default 0.5905)",
            0.0f, 5.905f, false, { thalAchTc }, { thalAchTc = it }),
        Param("thal_ne_tc", "Thalamus", "Thal Ne Tc",
            "AetherCortex --thal-ne-tc (default 0.6914)",
            0.0f, 6.914f, false, { thalNeTc }, { thalNeTc = it }),
        Param("thal_ach_trn", "Thalamus", "Thal Ach Trn",
            "AetherCortex --thal-ach-trn (default 0.4244)",
            0.0f, 4.244f, false, { thalAchTrn }, { thalAchTrn = it }),
        Param("thal_ne_trn", "Thalamus", "Thal Ne Trn",
            "AetherCortex --thal-ne-trn (default 0.7761)",
            0.0f, 7.761f, false, { thalNeTrn }, { thalNeTrn = it }),
        Param("thal_nm_offset", "Thalamus", "Thal Nm Offset",
            "AetherCortex --thal-nm-offset (default -0.02932)",
            -0.2932f, 1.0f, false, { thalNmOffset }, { thalNmOffset = it }),
        Param("bg_pst_salience", "Basal ganglia", "Bg Pst Salience",
            "AetherCortex --bg-pst-salience (default 30.0)",
            0.0f, 300.0f, false, { bgPstSalience }, { bgPstSalience = it }),
        Param("bg_pd_da", "Basal ganglia", "Bg Pd Da",
            "AetherCortex --bg-pd-da (default 0.15)",
            0.0f, 1.5f, false, { bgPdDa }, { bgPdDa = it }),
        Param("bg_med_da", "Basal ganglia", "Bg Med Da",
            "AetherCortex --bg-med-da (default 0.9)",
            0.0f, 9.0f, false, { bgMedDa }, { bgMedDa = it }),
        Param("bg_cells_per_channel", "Basal ganglia", "Bg Cells Per Channel",
            "AetherCortex --bg-cells-per-channel (default 10)",
            0.0f, 100.0f, true, { bgCellsPerChannel.toFloat() }, { bgCellsPerChannel = it.toInt() }),
        Param("bg_heterogeneity", "Basal ganglia", "Bg Heterogeneity",
            "AetherCortex --bg-heterogeneity (default 0.1)",
            0.0f, 1.0f, false, { bgHeterogeneity }, { bgHeterogeneity = it }),
        Param("bg_off_channel", "Basal ganglia", "Bg Off Channel",
            "AetherCortex --bg-off-channel (default 0.05)",
            0.0f, 1.0f, false, { bgOffChannel }, { bgOffChannel = it }),
        Param("bg_bias_msn", "Basal ganglia", "Bg Bias Msn",
            "AetherCortex --bg-bias-msn (default 0.0)",
            0.0f, 1.0f, false, { bgBiasMsn }, { bgBiasMsn = it }),
        Param("bg_bias_fsi", "Basal ganglia", "Bg Bias Fsi",
            "AetherCortex --bg-bias-fsi (default 65.5)",
            0.0f, 655.0f, false, { bgBiasFsi }, { bgBiasFsi = it }),
        Param("bg_bias_gpe", "Basal ganglia", "Bg Bias Gpe",
            "AetherCortex --bg-bias-gpe (default 90.8)",
            0.0f, 908.0f, false, { bgBiasGpe }, { bgBiasGpe = it }),
        Param("bg_bias_stn", "Basal ganglia", "Bg Bias Stn",
            "AetherCortex --bg-bias-stn (default 223.3)",
            0.0f, 2233.0f, false, { bgBiasStn }, { bgBiasStn = it }),
        Param("bg_bias_gpi", "Basal ganglia", "Bg Bias Gpi",
            "AetherCortex --bg-bias-gpi (default 504.1)",
            0.0f, 5041.0f, false, { bgBiasGpi }, { bgBiasGpi = it }),
        Param("bg_da_ref", "Basal ganglia", "Bg Da Ref",
            "AetherCortex --bg-da-ref (default 0.5)",
            0.0f, 5.0f, false, { bgDaRef }, { bgDaRef = it }),
        Param("bg_d1_gain", "Basal ganglia", "Bg D1 Gain",
            "AetherCortex --bg-d1-gain (default 1.0)",
            0.0f, 10.0f, false, { bgD1Gain }, { bgD1Gain = it }),
        Param("bg_d2_gain", "Basal ganglia", "Bg D2 Gain",
            "AetherCortex --bg-d2-gain (default 1.0)",
            0.0f, 10.0f, false, { bgD2Gain }, { bgD2Gain = it }),
        Param("bg_d2_kd", "Basal ganglia", "Bg D2 Kd",
            "AetherCortex --bg-d2-kd (default 0.5)",
            0.0f, 5.0f, false, { bgD2Kd }, { bgD2Kd = it }),
        Param("bg_burst_ceiling", "Basal ganglia", "Bg Burst Ceiling",
            "AetherCortex --bg-burst-ceiling (default 2.0)",
            0.0f, 20.0f, false, { bgBurstCeiling }, { bgBurstCeiling = it }),
        Param("bg_tau_exc_ms", "Basal ganglia", "Bg Tau Exc Ms",
            "AetherCortex --bg-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { bgTauExcMs }, { bgTauExcMs = it }),
        Param("bg_tau_inh_ms", "Basal ganglia", "Bg Tau Inh Ms",
            "AetherCortex --bg-tau-inh-ms (default 10.0)",
            0.0f, 100.0f, false, { bgTauInhMs }, { bgTauInhMs = it }),
        Param("bg_ctx_msn", "Basal ganglia", "Bg Ctx Msn",
            "AetherCortex --bg-ctx-msn (default 1653.4)",
            0.0f, 16534.0f, false, { bgCtxMsn }, { bgCtxMsn = it }),
        Param("bg_ctx_fsi", "Basal ganglia", "Bg Ctx Fsi",
            "AetherCortex --bg-ctx-fsi (default 104.9)",
            0.0f, 1049.0f, false, { bgCtxFsi }, { bgCtxFsi = it }),
        Param("bg_ctx_stn", "Basal ganglia", "Bg Ctx Stn",
            "AetherCortex --bg-ctx-stn (default 468.9)",
            0.0f, 4689.0f, false, { bgCtxStn }, { bgCtxStn = it }),
        Param("bg_fsi_msn", "Basal ganglia", "Bg Fsi Msn",
            "AetherCortex --bg-fsi-msn (default 63.8)",
            0.0f, 638.0f, false, { bgFsiMsn }, { bgFsiMsn = it }),
        Param("bg_msn_msn", "Basal ganglia", "Bg Msn Msn",
            "AetherCortex --bg-msn-msn (default 425.2)",
            0.0f, 4252.0f, false, { bgMsnMsn }, { bgMsnMsn = it }),
        Param("bg_d2_gpe", "Basal ganglia", "Bg D2 Gpe",
            "AetherCortex --bg-d2-gpe (default 396.7)",
            0.0f, 3967.0f, false, { bgD2Gpe }, { bgD2Gpe = it }),
        Param("bg_gpe_gpe", "Basal ganglia", "Bg Gpe Gpe",
            "AetherCortex --bg-gpe-gpe (default 132.4)",
            0.0f, 1324.0f, false, { bgGpeGpe }, { bgGpeGpe = it }),
        Param("bg_gpe_stn", "Basal ganglia", "Bg Gpe Stn",
            "AetherCortex --bg-gpe-stn (default 1363.0)",
            0.0f, 13630.0f, false, { bgGpeStn }, { bgGpeStn = it }),
        Param("bg_d1_gpi", "Basal ganglia", "Bg D1 Gpi",
            "AetherCortex --bg-d1-gpi (default 1343.2)",
            0.0f, 13432.0f, false, { bgD1Gpi }, { bgD1Gpi = it }),
        Param("bg_gpe_gpi", "Basal ganglia", "Bg Gpe Gpi",
            "AetherCortex --bg-gpe-gpi (default 490.0)",
            0.0f, 4900.0f, false, { bgGpeGpi }, { bgGpeGpi = it }),
        Param("bg_stn_gpe", "Basal ganglia", "Bg Stn Gpe",
            "AetherCortex --bg-stn-gpe (default 6000.0)",
            0.0f, 60000.0f, false, { bgStnGpe }, { bgStnGpe = it }),
        Param("bg_stn_gpi", "Basal ganglia", "Bg Stn Gpi",
            "AetherCortex --bg-stn-gpi (default 310.1)",
            0.0f, 3101.0f, false, { bgStnGpi }, { bgStnGpi = it }),
        Param("bg_stdp_tau_ms", "Basal ganglia", "Bg Stdp Tau Ms",
            "AetherCortex --bg-stdp-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { bgStdpTauMs }, { bgStdpTauMs = it }),
        Param("bg_stdp_ltd", "Basal ganglia", "Bg Stdp Ltd",
            "AetherCortex --bg-stdp-ltd (default 0.5)",
            0.0f, 5.0f, false, { bgStdpLtd }, { bgStdpLtd = it }),
        Param("bg_learning_rate", "Basal ganglia", "Bg Learning Rate",
            "AetherCortex --bg-learning-rate (default 0.05)",
            0.0f, 1.0f, false, { bgLearningRate }, { bgLearningRate = it }),
        Param("bg_w_max", "Basal ganglia", "Bg W Max",
            "AetherCortex --bg-w-max (default 1.0)",
            0.0f, 10.0f, false, { bgWMax }, { bgWMax = it }),
        Param("bg_select_fraction", "Basal ganglia", "Bg Select Fraction",
            "AetherCortex --bg-select-fraction (default 0.5)",
            0.0f, 5.0f, false, { bgSelectFraction }, { bgSelectFraction = it }),
        Param("cb_cognitive_expansion", "Cerebellum", "Cb Cognitive Expansion",
            "AetherCortex --cb-cognitive-expansion (default 4)",
            0.0f, 40.0f, true, { cbCognitiveExpansion.toFloat() }, { cbCognitiveExpansion = it.toInt() }),
        Param("cb_speaking_threshold", "Cerebellum", "Cb Speaking Threshold",
            "AetherCortex --cb-speaking-threshold (default 0.02)",
            0.0f, 1.0f, false, { cbSpeakingThreshold }, { cbSpeakingThreshold = it }),
        Param("cb_error_gain", "Cerebellum", "Cb Error Gain",
            "AetherCortex --cb-error-gain (default 1.0)",
            0.0f, 10.0f, false, { cbErrorGain }, { cbErrorGain = it }),
        Param("cb_gain_max", "Cerebellum", "Cb Gain Max",
            "AetherCortex --cb-gain-max (default 2.0)",
            0.0f, 20.0f, false, { cbGainMax }, { cbGainMax = it }),
        Param("cb_pred_scale", "Cerebellum", "Cb Pred Scale",
            "AetherCortex --cb-pred-scale (default 2.0)",
            0.0f, 20.0f, false, { cbPredScale }, { cbPredScale = it }),
        Param("cb_attenuation", "Cerebellum", "Cb Attenuation",
            "AetherCortex --cb-attenuation (default 0.8)",
            0.0f, 8.0f, false, { cbAttenuation }, { cbAttenuation = it }),
        Param("cb_md_gain", "Cerebellum", "Cb Md Gain",
            "AetherCortex --cb-md-gain (default 0.5)",
            0.0f, 5.0f, false, { cbMdGain }, { cbMdGain = it }),
        Param("cb_cog_ref_hz", "Cerebellum", "Cb Cog Ref Hz",
            "AetherCortex --cb-cog-ref-hz (default 20.0)",
            0.0f, 200.0f, false, { cbCogRefHz }, { cbCogRefHz = it }),
        Param("cb_us_drive", "Cerebellum", "Cb Us Drive",
            "AetherCortex --cb-us-drive (default 1.0)",
            0.0f, 10.0f, false, { cbUsDrive }, { cbUsDrive = it }),
        Param("cb_expansion", "Cerebellum", "Cb Expansion",
            "AetherCortex --cb-expansion (default 10)",
            0.0f, 100.0f, true, { cbExpansion.toFloat() }, { cbExpansion = it.toInt() }),
        Param("cb_mf_per_gr", "Cerebellum", "Cb Mf Per Gr",
            "AetherCortex --cb-mf-per-gr (default 4)",
            0.0f, 40.0f, true, { cbMfPerGr.toFloat() }, { cbMfPerGr = it.toInt() }),
        Param("cb_gr_per_go", "Cerebellum", "Cb Gr Per Go",
            "AetherCortex --cb-gr-per-go (default 50)",
            0.0f, 500.0f, true, { cbGrPerGo.toFloat() }, { cbGrPerGo = it.toInt() }),
        Param("cb_pc_per_zone", "Cerebellum", "Cb Pc Per Zone",
            "AetherCortex --cb-pc-per-zone (default 2)",
            0.0f, 20.0f, true, { cbPcPerZone.toFloat() }, { cbPcPerZone = it.toInt() }),
        Param("cb_heterogeneity", "Cerebellum", "Cb Heterogeneity",
            "AetherCortex --cb-heterogeneity (default 0.1)",
            0.0f, 1.0f, false, { cbHeterogeneity }, { cbHeterogeneity = it }),
        Param("cb_bias_go", "Cerebellum", "Cb Bias Go",
            "AetherCortex --cb-bias-go (default 14.0)",
            0.0f, 140.0f, false, { cbBiasGo }, { cbBiasGo = it }),
        Param("cb_bias_mli", "Cerebellum", "Cb Bias Mli",
            "AetherCortex --cb-bias-mli (default 10.0)",
            0.0f, 100.0f, false, { cbBiasMli }, { cbBiasMli = it }),
        Param("cb_bias_pc", "Cerebellum", "Cb Bias Pc",
            "AetherCortex --cb-bias-pc (default 366.4)",
            0.0f, 3664.0f, false, { cbBiasPc }, { cbBiasPc = it }),
        Param("cb_bias_dcn", "Cerebellum", "Cb Bias Dcn",
            "AetherCortex --cb-bias-dcn (default 447.7)",
            0.0f, 4477.0f, false, { cbBiasDcn }, { cbBiasDcn = it }),
        Param("cb_bias_io", "Cerebellum", "Cb Bias Io",
            "AetherCortex --cb-bias-io (default 121.1)",
            0.0f, 1211.0f, false, { cbBiasIo }, { cbBiasIo = it }),
        Param("cb_dcn_rest_hz", "Cerebellum", "Cb Dcn Rest Hz",
            "AetherCortex --cb-dcn-rest-hz (default 40.0)",
            0.0f, 400.0f, false, { cbDcnRestHz }, { cbDcnRestHz = it }),
        Param("cb_tau_exc_ms", "Cerebellum", "Cb Tau Exc Ms",
            "AetherCortex --cb-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { cbTauExcMs }, { cbTauExcMs = it }),
        Param("cb_tau_inh_ms", "Cerebellum", "Cb Tau Inh Ms",
            "AetherCortex --cb-tau-inh-ms (default 10.0)",
            0.0f, 100.0f, false, { cbTauInhMs }, { cbTauInhMs = it }),
        Param("cb_tau_golgi_ms", "Cerebellum", "Cb Tau Golgi Ms",
            "AetherCortex --cb-tau-golgi-ms (default 50.0)",
            0.0f, 500.0f, false, { cbTauGolgiMs }, { cbTauGolgiMs = it }),
        Param("cb_tau_slow_ms", "Cerebellum", "Cb Tau Slow Ms",
            "AetherCortex --cb-tau-slow-ms (default 40.0)",
            0.0f, 400.0f, false, { cbTauSlowMs }, { cbTauSlowMs = it }),
        Param("cb_tau_no_ms", "Cerebellum", "Cb Tau No Ms",
            "AetherCortex --cb-tau-no-ms (default 50.0)",
            0.0f, 500.0f, false, { cbTauNoMs }, { cbTauNoMs = it }),
        Param("cb_elig_tau_ms", "Cerebellum", "Cb Elig Tau Ms",
            "AetherCortex --cb-elig-tau-ms (default 100.0)",
            0.0f, 1000.0f, false, { cbEligTauMs }, { cbEligTauMs = it }),
        Param("cb_mf_gr", "Cerebellum", "Cb Mf Gr",
            "AetherCortex --cb-mf-gr (default 38.4)",
            0.0f, 384.0f, false, { cbMfGr }, { cbMfGr = it }),
        Param("cb_mf_gr_slow", "Cerebellum", "Cb Mf Gr Slow",
            "AetherCortex --cb-mf-gr-slow (default 7.9)",
            0.0f, 79.0f, false, { cbMfGrSlow }, { cbMfGrSlow = it }),
        Param("cb_mf_go", "Cerebellum", "Cb Mf Go",
            "AetherCortex --cb-mf-go (default 141.8)",
            0.0f, 1418.0f, false, { cbMfGo }, { cbMfGo = it }),
        Param("cb_gr_go", "Cerebellum", "Cb Gr Go",
            "AetherCortex --cb-gr-go (default 2106.4)",
            0.0f, 21064.0f, false, { cbGrGo }, { cbGrGo = it }),
        Param("cb_go_gr", "Cerebellum", "Cb Go Gr",
            "AetherCortex --cb-go-gr (default 3.4)",
            0.0f, 34.0f, false, { cbGoGr }, { cbGoGr = it }),
        Param("cb_gr_mli", "Cerebellum", "Cb Gr Mli",
            "AetherCortex --cb-gr-mli (default 1897.2)",
            0.0f, 18972.0f, false, { cbGrMli }, { cbGrMli = it }),
        Param("cb_mli_pc", "Cerebellum", "Cb Mli Pc",
            "AetherCortex --cb-mli-pc (default 329.9)",
            0.0f, 3299.0f, false, { cbMliPc }, { cbMliPc = it }),
        Param("cb_pf_pc", "Cerebellum", "Cb Pf Pc",
            "AetherCortex --cb-pf-pc (default 2238.8)",
            0.0f, 22388.0f, false, { cbPfPc }, { cbPfPc = it }),
        Param("cb_cf_pc", "Cerebellum", "Cb Cf Pc",
            "AetherCortex --cb-cf-pc (default 2000.0)",
            0.0f, 20000.0f, false, { cbCfPc }, { cbCfPc = it }),
        Param("cb_pc_dcn", "Cerebellum", "Cb Pc Dcn",
            "AetherCortex --cb-pc-dcn (default 300.0)",
            0.0f, 3000.0f, false, { cbPcDcn }, { cbPcDcn = it }),
        Param("cb_mf_dcn", "Cerebellum", "Cb Mf Dcn",
            "AetherCortex --cb-mf-dcn (default 283.7)",
            0.0f, 2837.0f, false, { cbMfDcn }, { cbMfDcn = it }),
        Param("cb_dcn_io", "Cerebellum", "Cb Dcn Io",
            "AetherCortex --cb-dcn-io (default 24.7)",
            0.0f, 247.0f, false, { cbDcnIo }, { cbDcnIo = it }),
        Param("cb_err_io", "Cerebellum", "Cb Err Io",
            "AetherCortex --cb-err-io (default 60.0)",
            0.0f, 600.0f, false, { cbErrIo }, { cbErrIo = it }),
        Param("cb_w_init", "Cerebellum", "Cb W Init",
            "AetherCortex --cb-w-init (default 0.5)",
            0.0f, 5.0f, false, { cbWInit }, { cbWInit = it }),
        Param("cb_w_max", "Cerebellum", "Cb W Max",
            "AetherCortex --cb-w-max (default 1.0)",
            0.0f, 10.0f, false, { cbWMax }, { cbWMax = it }),
        Param("cb_ltd", "Cerebellum", "Cb Ltd",
            "AetherCortex --cb-ltd (default 0.01)",
            0.0f, 1.0f, false, { cbLtd }, { cbLtd = it }),
        Param("cb_ltp", "Cerebellum", "Cb Ltp",
            "AetherCortex --cb-ltp (default 0.002)",
            0.0f, 1.0f, false, { cbLtp }, { cbLtp = it }),
        Param("grid_modules", "Hippocampal formation", "Grid Modules",
            "AetherCortex --grid-modules (default 4)",
            0.0f, 40.0f, true, { gridModules.toFloat() }, { gridModules = it.toInt() }),
        Param("grid_per_module", "Hippocampal formation", "Grid Per Module",
            "AetherCortex --grid-per-module (default 32)",
            0.0f, 320.0f, true, { gridPerModule.toFloat() }, { gridPerModule = it.toInt() }),
        Param("grid_spacing_m", "Hippocampal formation", "Grid Spacing M",
            "AetherCortex --grid-spacing-m (default 0.3)",
            0.0f, 3.0f, false, { gridSpacingM }, { gridSpacingM = it }),
        Param("grid_peak_hz", "Hippocampal formation", "Grid Peak Hz",
            "AetherCortex --grid-peak-hz (default 20.0)",
            0.0f, 200.0f, false, { gridPeakHz }, { gridPeakHz = it }),
        Param("grid_sharpness", "Hippocampal formation", "Grid Sharpness",
            "AetherCortex --grid-sharpness (default 3.0)",
            0.0f, 30.0f, false, { gridSharpness }, { gridSharpness = it }),
        Param("grid_input_gain", "Hippocampal formation", "Grid Input Gain",
            "AetherCortex --grid-input-gain (default 4.0)",
            0.0f, 40.0f, false, { gridInputGain }, { gridInputGain = it }),
        Param("dg_expansion", "Hippocampal formation", "Dg Expansion",
            "AetherCortex --dg-expansion (default 4)",
            0.0f, 40.0f, true, { dgExpansion.toFloat() }, { dgExpansion = it.toInt() }),
        Param("dg_inputs", "Hippocampal formation", "Dg Inputs",
            "AetherCortex --dg-inputs (default 20)",
            0.0f, 200.0f, true, { dgInputs.toFloat() }, { dgInputs = it.toInt() }),
        Param("ca3_pp_inputs", "Hippocampal formation", "Ca3 Pp Inputs",
            "AetherCortex --ca3-pp-inputs (default 20)",
            0.0f, 200.0f, true, { ca3PpInputs.toFloat() }, { ca3PpInputs = it.toInt() }),
        Param("ca3_mf_inputs", "Hippocampal formation", "Ca3 Mf Inputs",
            "AetherCortex --ca3-mf-inputs (default 6)",
            0.0f, 60.0f, true, { ca3MfInputs.toFloat() }, { ca3MfInputs = it.toInt() }),
        Param("hpc_basket_ratio", "Hippocampal formation", "Hpc Basket Ratio",
            "AetherCortex --hpc-basket-ratio (default 20)",
            0.0f, 200.0f, true, { hpcBasketRatio.toFloat() }, { hpcBasketRatio = it.toInt() }),
        Param("sc_base", "Hippocampal formation", "Sc Base",
            "AetherCortex --sc-base (default 0.05)",
            0.0f, 1.0f, false, { scBase }, { scBase = it }),
        Param("mf_u0", "Hippocampal formation", "Mf U0",
            "AetherCortex --mf-u0 (default 0.1)",
            0.0f, 1.0f, false, { mfU0 }, { mfU0 = it }),
        Param("mf_facilitation", "Hippocampal formation", "Mf Facilitation",
            "AetherCortex --mf-facilitation (default 0.25)",
            0.0f, 2.5f, false, { mfFacilitation }, { mfFacilitation = it }),
        Param("mf_tau_f_ms", "Hippocampal formation", "Mf Tau F Ms",
            "AetherCortex --mf-tau-f-ms (default 500.0)",
            0.0f, 5000.0f, false, { mfTauFMs }, { mfTauFMs = it }),
        Param("hpc_stdp_tau_ms", "Hippocampal formation", "Hpc Stdp Tau Ms",
            "AetherCortex --hpc-stdp-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { hpcStdpTauMs }, { hpcStdpTauMs = it }),
        Param("hpc_tau_exc_ms", "Hippocampal formation", "Hpc Tau Exc Ms",
            "AetherCortex --hpc-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { hpcTauExcMs }, { hpcTauExcMs = it }),
        Param("hpc_tau_inh_ms", "Hippocampal formation", "Hpc Tau Inh Ms",
            "AetherCortex --hpc-tau-inh-ms (default 10.0)",
            0.0f, 100.0f, false, { hpcTauInhMs }, { hpcTauInhMs = it }),
        Param("hpc_bias_pyr", "Hippocampal formation", "Hpc Bias Pyr",
            "AetherCortex --hpc-bias-pyr (default -10.0)",
            -100.0f, 1.0f, false, { hpcBiasPyr }, { hpcBiasPyr = it }),
        Param("hpc_bias_sub", "Hippocampal formation", "Hpc Bias Sub",
            "AetherCortex --hpc-bias-sub (default 30.0)",
            0.0f, 300.0f, false, { hpcBiasSub }, { hpcBiasSub = it }),
        Param("hpc_bias_bc", "Hippocampal formation", "Hpc Bias Bc",
            "AetherCortex --hpc-bias-bc (default 30.0)",
            0.0f, 300.0f, false, { hpcBiasBc }, { hpcBiasBc = it }),
        Param("w_pp_dg", "Hippocampal formation", "W Pp Dg",
            "AetherCortex --w-pp-dg (default 60.0)",
            0.0f, 600.0f, false, { wPpDg }, { wPpDg = it }),
        Param("w_pp_ca3", "Hippocampal formation", "W Pp Ca3",
            "AetherCortex --w-pp-ca3 (default 30.0)",
            0.0f, 300.0f, false, { wPpCa3 }, { wPpCa3 = it }),
        Param("w_mf", "Hippocampal formation", "W Mf",
            "AetherCortex --w-mf (default 1200.0)",
            0.0f, 12000.0f, false, { wMf }, { wMf = it }),
    )

    private fun params3(): List<Param> = listOf(
        Param("w_rc", "Hippocampal formation", "W Rc",
            "AetherCortex --w-rc (default 714.3)",
            0.0f, 7143.0f, false, { wRc }, { wRc = it }),
        Param("w_sc", "Hippocampal formation", "W Sc",
            "AetherCortex --w-sc (default 316.3)",
            0.0f, 3163.0f, false, { wSc }, { wSc = it }),
        Param("w_ta", "Hippocampal formation", "W Ta",
            "AetherCortex --w-ta (default 450.0)",
            0.0f, 4500.0f, false, { wTa }, { wTa = it }),
        Param("w_ta_grid", "Hippocampal formation", "W Ta Grid",
            "AetherCortex --w-ta-grid (default 300.0)",
            0.0f, 3000.0f, false, { wTaGrid }, { wTaGrid = it }),
        Param("ca1_grid_inputs", "Hippocampal formation", "Ca1 Grid Inputs",
            "AetherCortex --ca1-grid-inputs (default 10)",
            0.0f, 100.0f, true, { ca1GridInputs.toFloat() }, { ca1GridInputs = it.toInt() }),
        Param("w_ca1_sub", "Hippocampal formation", "W Ca1 Sub",
            "AetherCortex --w-ca1-sub (default 400.0)",
            0.0f, 4000.0f, false, { wCa1Sub }, { wCa1Sub = it }),
        Param("w_dg_bc", "Hippocampal formation", "W Dg Bc",
            "AetherCortex --w-dg-bc (default 6000.0)",
            0.0f, 60000.0f, false, { wDgBc }, { wDgBc = it }),
        Param("w_bc_dg", "Hippocampal formation", "W Bc Dg",
            "AetherCortex --w-bc-dg (default 200.0)",
            0.0f, 2000.0f, false, { wBcDg }, { wBcDg = it }),
        Param("w_ca3_bc", "Hippocampal formation", "W Ca3 Bc",
            "AetherCortex --w-ca3-bc (default 2431.0)",
            0.0f, 24310.0f, false, { wCa3Bc }, { wCa3Bc = it }),
        Param("w_bc_ca3", "Hippocampal formation", "W Bc Ca3",
            "AetherCortex --w-bc-ca3 (default 962.2)",
            0.0f, 9622.0f, false, { wBcCa3 }, { wBcCa3 = it }),
        Param("w_ca1_bc", "Hippocampal formation", "W Ca1 Bc",
            "AetherCortex --w-ca1-bc (default 2685.0)",
            0.0f, 26850.0f, false, { wCa1Bc }, { wCa1Bc = it }),
        Param("w_bc_ca1", "Hippocampal formation", "W Bc Ca1",
            "AetherCortex --w-bc-ca1 (default 1340.0)",
            0.0f, 13400.0f, false, { wBcCa1 }, { wBcCa1 = it }),
        Param("theta_inhibition", "Hippocampal formation", "Theta Inhibition",
            "AetherCortex --theta-inhibition (default 200.0)",
            0.0f, 2000.0f, false, { thetaInhibition }, { thetaInhibition = it }),
        Param("ach_rec_suppression", "Hippocampal formation", "Ach Rec Suppression",
            "AetherCortex --ach-rec-suppression (default 0.8416)",
            0.0f, 8.416f, false, { achRecSuppression }, { achRecSuppression = it }),
        Param("ach_plasticity_gain", "Hippocampal formation", "Ach Plasticity Gain",
            "AetherCortex --ach-plasticity-gain (default 2.0)",
            0.0f, 20.0f, false, { achPlasticityGain }, { achPlasticityGain = it }),
        Param("ca3_rc_rate", "Hippocampal formation", "Ca3 Rc Rate",
            "AetherCortex --ca3-rc-rate (default 0.3991)",
            0.0f, 3.991f, false, { ca3RcRate }, { ca3RcRate = it }),
        Param("ca3_stdp_ltd", "Hippocampal formation", "Ca3 Stdp Ltd",
            "AetherCortex --ca3-stdp-ltd (default 0.479)",
            0.0f, 4.79f, false, { ca3StdpLtd }, { ca3StdpLtd = it }),
        Param("sc_rate", "Hippocampal formation", "Sc Rate",
            "AetherCortex --sc-rate (default 0.1397)",
            0.0f, 1.3969999999999998f, false, { scRate }, { scRate = it }),
        Param("dg_rate", "Hippocampal formation", "Dg Rate",
            "AetherCortex --dg-rate (default 0.0005)",
            0.0f, 1.0f, false, { dgRate }, { dgRate = it }),
        Param("hpc_w_max", "Hippocampal formation", "Hpc W Max",
            "AetherCortex --hpc-w-max (default 1.0)",
            0.0f, 10.0f, false, { hpcWMax }, { hpcWMax = it }),
        Param("hpc_sum_max", "Hippocampal formation", "Hpc Sum Max",
            "AetherCortex --hpc-sum-max (default 10.67)",
            0.0f, 106.7f, false, { hpcSumMax }, { hpcSumMax = it }),
        Param("hpc_forget_tau_ms", "Hippocampal formation", "Hpc Forget Tau Ms",
            "AetherCortex --hpc-forget-tau-ms (default 172800000.0)",
            0.0f, 1728000000.0f, false, { hpcForgetTauMs }, { hpcForgetTauMs = it }),
        Param("cortex_rate", "Hippocampal formation", "Cortex Rate",
            "AetherCortex --cortex-rate (default 0.02)",
            0.0f, 1.0f, false, { cortexRate }, { cortexRate = it }),
        Param("cortex_decay", "Hippocampal formation", "Cortex Decay",
            "AetherCortex --cortex-decay (default 0.0005)",
            0.0f, 1.0f, false, { cortexDecay }, { cortexDecay = it }),
        Param("cortex_w_max", "Hippocampal formation", "Cortex W Max",
            "AetherCortex --cortex-w-max (default 1.0)",
            0.0f, 10.0f, false, { cortexWMax }, { cortexWMax = it }),
        Param("ripple_seed_cells", "Hippocampal formation", "Ripple Seed Cells",
            "AetherCortex --ripple-seed-cells (default 10)",
            0.0f, 100.0f, true, { rippleSeedCells.toFloat() }, { rippleSeedCells = it.toInt() }),
        Param("ripple_seed_pa", "Hippocampal formation", "Ripple Seed Pa",
            "AetherCortex --ripple-seed-pa (default 1430.0)",
            0.0f, 14300.0f, false, { rippleSeedPa }, { rippleSeedPa = it }),
        Param("ripple_seed_ms", "Hippocampal formation", "Ripple Seed Ms",
            "AetherCortex --ripple-seed-ms (default 8)",
            0.0f, 80.0f, true, { rippleSeedMs.toFloat() }, { rippleSeedMs = it.toInt() }),
        Param("ripple_ms", "Hippocampal formation", "Ripple Ms",
            "AetherCortex --ripple-ms (default 120)",
            0.0f, 1200.0f, true, { rippleMs.toFloat() }, { rippleMs = it.toInt() }),
        Param("rest_ec_hz", "Hippocampal formation", "Rest Ec Hz",
            "AetherCortex --rest-ec-hz (default 0.5)",
            0.0f, 5.0f, false, { restEcHz }, { restEcHz = it }),
        Param("replay_store_repeats", "Hippocampal formation", "Replay Store Repeats",
            "AetherCortex --replay-store-repeats (default 15)",
            0.0f, 150.0f, true, { replayStoreRepeats.toFloat() }, { replayStoreRepeats = it.toInt() }),
        Param("hpc_test_on_hz", "Hippocampal formation", "Hpc Test On Hz",
            "AetherCortex --hpc-test-on-hz (default 40.0)",
            0.0f, 400.0f, false, { hpcTestOnHz }, { hpcTestOnHz = it }),
        Param("hpc_test_off_hz", "Hippocampal formation", "Hpc Test Off Hz",
            "AetherCortex --hpc-test-off-hz (default 1.0)",
            0.0f, 10.0f, false, { hpcTestOffHz }, { hpcTestOffHz = it }),
        Param("place_walk_speed", "Hippocampal formation", "Place Walk Speed",
            "AetherCortex --place-walk-speed (default 0.25)",
            0.0f, 2.5f, false, { placeWalkSpeed }, { placeWalkSpeed = it }),
        Param("precession_peak_pa", "Hippocampal formation", "Precession Peak Pa",
            "AetherCortex --precession-peak-pa (default 250.0)",
            0.0f, 2500.0f, false, { precessionPeakPa }, { precessionPeakPa = it }),
        Param("cortex_recall_gain", "Hippocampal formation", "Cortex Recall Gain",
            "AetherCortex --cortex-recall-gain (default 0.5)",
            0.0f, 5.0f, false, { cortexRecallGain }, { cortexRecallGain = it }),
        Param("ach_novelty_gain", "Hippocampal formation", "Ach Novelty Gain",
            "AetherCortex --ach-novelty-gain (default 0.6)",
            0.0f, 6.0f, false, { achNoveltyGain }, { achNoveltyGain = it }),
        Param("replay_events", "Hippocampal formation", "Replay Events",
            "AetherCortex --replay-events (default 200)",
            0.0f, 2000.0f, true, { replayEvents.toFloat() }, { replayEvents = it.toInt() }),
        Param("replay_events_awake", "Hippocampal formation", "Replay Events Awake",
            "AetherCortex --replay-events-awake (default 20)",
            0.0f, 200.0f, true, { replayEventsAwake.toFloat() }, { replayEventsAwake = it.toInt() }),
        Param("sc_n_tc", "Hippocampal formation", "Sc N Tc",
            "AetherCortex --sc-n-tc (default 64)",
            0.0f, 640.0f, true, { scNTc.toFloat() }, { scNTc = it.toInt() }),
        Param("sc_tc_per_sector", "Hippocampal formation", "Sc Tc Per Sector",
            "AetherCortex --sc-tc-per-sector (default 8)",
            0.0f, 80.0f, true, { scTcPerSector.toFloat() }, { scTcPerSector = it.toInt() }),
        Param("sc_trn_per_sector", "Hippocampal formation", "Sc Trn Per Sector",
            "AetherCortex --sc-trn-per-sector (default 2)",
            0.0f, 20.0f, true, { scTrnPerSector.toFloat() }, { scTrnPerSector = it.toInt() }),
        Param("sc_tau_r_ms", "Hippocampal formation", "Sc Tau R Ms",
            "AetherCortex --sc-tau-r-ms (default 10.0)",
            0.0f, 100.0f, false, { scTauRMs }, { scTauRMs = it }),
        Param("sc_tau_a_ms", "Hippocampal formation", "Sc Tau A Ms",
            "AetherCortex --sc-tau-a-ms (default 1000.0)",
            0.0f, 10000.0f, false, { scTauAMs }, { scTauAMs = it }),
        Param("sc_w", "Hippocampal formation", "Sc W",
            "AetherCortex --sc-w (default 6.0)",
            0.0f, 60.0f, false, { scW }, { scW = it }),
        Param("sc_columns", "Hippocampal formation", "Sc Columns",
            "AetherCortex --sc-columns (default 6)",
            0.0f, 60.0f, true, { scColumns.toFloat() }, { scColumns = it.toInt() }),
        Param("sc_long_range", "Hippocampal formation", "Sc Long Range",
            "AetherCortex --sc-long-range (default 0.45)",
            0.0f, 4.5f, false, { scLongRange }, { scLongRange = it }),
        Param("sc_b", "Hippocampal formation", "Sc B",
            "AetherCortex --sc-b (default 1.13)",
            0.0f, 11.299999999999999f, false, { scB }, { scB = it }),
        Param("sc_adapt_ach", "Hippocampal formation", "Sc Adapt Ach",
            "AetherCortex --sc-adapt-ach (default 0.95)",
            0.0f, 9.5f, false, { scAdaptAch }, { scAdaptAch = it }),
        Param("sc_adapt_ne", "Hippocampal formation", "Sc Adapt Ne",
            "AetherCortex --sc-adapt-ne (default 0.6)",
            0.0f, 6.0f, false, { scAdaptNe }, { scAdaptNe = it }),
        Param("sc_adapt_min", "Hippocampal formation", "Sc Adapt Min",
            "AetherCortex --sc-adapt-min (default 0.05)",
            0.0f, 1.0f, false, { scAdaptMin }, { scAdaptMin = it }),
        Param("sc_i0", "Hippocampal formation", "Sc I0",
            "AetherCortex --sc-i0 (default -1.955)",
            -19.55f, 1.0f, false, { scI0 }, { scI0 = it }),
        Param("sc_i_ach", "Hippocampal formation", "Sc I Ach",
            "AetherCortex --sc-i-ach (default 0.829)",
            0.0f, 8.29f, false, { scIAch }, { scIAch = it }),
        Param("sc_i_ne", "Hippocampal formation", "Sc I Ne",
            "AetherCortex --sc-i-ne (default 1.049)",
            0.0f, 10.489999999999998f, false, { scINe }, { scINe = it }),
        Param("sc_i_ha", "Hippocampal formation", "Sc I Ha",
            "AetherCortex --sc-i-ha (default 0.3)",
            0.0f, 3.0f, false, { scIHa }, { scIHa = it }),
        Param("sc_i_ado", "Hippocampal formation", "Sc I Ado",
            "AetherCortex --sc-i-ado (default 0.88)",
            0.0f, 8.8f, false, { scIAdo }, { scIAdo = it }),
        Param("sc_i_tc", "Hippocampal formation", "Sc I Tc",
            "AetherCortex --sc-i-tc (default 0.3)",
            0.0f, 3.0f, false, { scITc }, { scITc = it }),
        Param("sc_tc_ref_hz", "Hippocampal formation", "Sc Tc Ref Hz",
            "AetherCortex --sc-tc-ref-hz (default 20.0)",
            0.0f, 200.0f, false, { scTcRefHz }, { scTcRefHz = it }),
        Param("sc_noise", "Hippocampal formation", "Sc Noise",
            "AetherCortex --sc-noise (default 0.35)",
            0.0f, 3.5f, false, { scNoise }, { scNoise = it }),
        Param("sc_noise_tau_ms", "Hippocampal formation", "Sc Noise Tau Ms",
            "AetherCortex --sc-noise-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { scNoiseTauMs }, { scNoiseTauMs = it }),
        Param("sc_r_max_hz", "Hippocampal formation", "Sc R Max Hz",
            "AetherCortex --sc-r-max-hz (default 20.0)",
            0.0f, 200.0f, false, { scRMaxHz }, { scRMaxHz = it }),
        Param("sc_v_down", "Hippocampal formation", "Sc V Down",
            "AetherCortex --sc-v-down (default -70.0)",
            -700.0f, 1.0f, false, { scVDown }, { scVDown = it }),
        Param("sc_v_up", "Hippocampal formation", "Sc V Up",
            "AetherCortex --sc-v-up (default -55.0)",
            -550.0f, 1.0f, false, { scVUp }, { scVUp = it }),
        Param("sc_h_tau_ms", "Hippocampal formation", "Sc H Tau Ms",
            "AetherCortex --sc-h-tau-ms (default 5.0)",
            0.0f, 50.0f, false, { scHTauMs }, { scHTauMs = it }),
        Param("sc_h_tau_a_ms", "Hippocampal formation", "Sc H Tau A Ms",
            "AetherCortex --sc-h-tau-a-ms (default 80.0)",
            0.0f, 800.0f, false, { scHTauAMs }, { scHTauAMs = it }),
        Param("sc_h_w", "Hippocampal formation", "Sc H W",
            "AetherCortex --sc-h-w (default 6.0)",
            0.0f, 60.0f, false, { scHW }, { scHW = it }),
        Param("sc_h_b", "Hippocampal formation", "Sc H B",
            "AetherCortex --sc-h-b (default 2.5)",
            0.0f, 25.0f, false, { scHB }, { scHB = it }),
        Param("sc_h_i0", "Hippocampal formation", "Sc H I0",
            "AetherCortex --sc-h-i0 (default -3.3)",
            -33.0f, 1.0f, false, { scHI0 }, { scHI0 = it }),
        Param("sc_h_ach", "Hippocampal formation", "Sc H Ach",
            "AetherCortex --sc-h-ach (default 1.5)",
            0.0f, 15.0f, false, { scHAch }, { scHAch = it }),
        Param("sc_h_ec", "Hippocampal formation", "Sc H Ec",
            "AetherCortex --sc-h-ec (default 0.6)",
            0.0f, 6.0f, false, { scHEc }, { scHEc = it }),
        Param("sc_h_re", "Hippocampal formation", "Sc H Re",
            "AetherCortex --sc-h-re (default 4.0)",
            0.0f, 40.0f, false, { scHRe }, { scHRe = it }),
        Param("sc_h_noise", "Hippocampal formation", "Sc H Noise",
            "AetherCortex --sc-h-noise (default 0.3)",
            0.0f, 3.0f, false, { scHNoise }, { scHNoise = it }),
        Param("sc_sensory_hz", "Hippocampal formation", "Sc Sensory Hz",
            "AetherCortex --sc-sensory-hz (default 20.0)",
            0.0f, 200.0f, false, { scSensoryHz }, { scSensoryHz = it }),
        Param("sc_sensory_sleep_hz", "Hippocampal formation", "Sc Sensory Sleep Hz",
            "AetherCortex --sc-sensory-sleep-hz (default 1.0)",
            0.0f, 10.0f, false, { scSensorySleepHz }, { scSensorySleepHz = it }),
        Param("sc_l6_tau_ms", "Hippocampal formation", "Sc L6 Tau Ms",
            "AetherCortex --sc-l6-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { scL6TauMs }, { scL6TauMs = it }),
        Param("sc_l6_gain", "Hippocampal formation", "Sc L6 Gain",
            "AetherCortex --sc-l6-gain (default 4.0)",
            0.0f, 40.0f, false, { scL6Gain }, { scL6Gain = it }),
        Param("sc_up_bin_ms", "Hippocampal formation", "Sc Up Bin Ms",
            "AetherCortex --sc-up-bin-ms (default 50.0)",
            0.0f, 500.0f, false, { scUpBinMs }, { scUpBinMs = it }),
        Param("sc_up_hz", "Hippocampal formation", "Sc Up Hz",
            "AetherCortex --sc-up-hz (default 2.0)",
            0.0f, 20.0f, false, { scUpHz }, { scUpHz = it }),
        Param("sc_spindle_bin_ms", "Hippocampal formation", "Sc Spindle Bin Ms",
            "AetherCortex --sc-spindle-bin-ms (default 250.0)",
            0.0f, 2500.0f, false, { scSpindleBinMs }, { scSpindleBinMs = it }),
        Param("sc_spindle_floor_hz", "Hippocampal formation", "Sc Spindle Floor Hz",
            "AetherCortex --sc-spindle-floor-hz (default 2.0)",
            0.0f, 20.0f, false, { scSpindleFloorHz }, { scSpindleFloorHz = it }),
        Param("sc_spindle_rel", "Hippocampal formation", "Sc Spindle Rel",
            "AetherCortex --sc-spindle-rel (default 0.3)",
            0.0f, 3.0f, false, { scSpindleRel }, { scSpindleRel = it }),
        Param("sc_ripple_bin_ms", "Hippocampal formation", "Sc Ripple Bin Ms",
            "AetherCortex --sc-ripple-bin-ms (default 10.0)",
            0.0f, 100.0f, false, { scRippleBinMs }, { scRippleBinMs = it }),
        Param("sc_ripple_fraction", "Hippocampal formation", "Sc Ripple Fraction",
            "AetherCortex --sc-ripple-fraction (default 0.5)",
            0.0f, 5.0f, false, { scRippleFraction }, { scRippleFraction = it }),
        Param("sc_ripple_gap_ms", "Hippocampal formation", "Sc Ripple Gap Ms",
            "AetherCortex --sc-ripple-gap-ms (default 100.0)",
            0.0f, 1000.0f, false, { scRippleGapMs }, { scRippleGapMs = it }),
        Param("sc_seconds", "Hippocampal formation", "Sc Seconds",
            "AetherCortex --sc-seconds (default 20.0)",
            0.0f, 200.0f, false, { scSeconds }, { scSeconds = it }),
        Param("sc_swa_lo_hz", "Hippocampal formation", "Sc Swa Lo Hz",
            "AetherCortex --sc-swa-lo-hz (default 0.5)",
            0.0f, 5.0f, false, { scSwaLoHz }, { scSwaLoHz = it }),
        Param("sc_swa_hi_hz", "Hippocampal formation", "Sc Swa Hi Hz",
            "AetherCortex --sc-swa-hi-hz (default 4.5)",
            0.0f, 45.0f, false, { scSwaHiHz }, { scSwaHiHz = it }),
        Param("amy_cells", "Amygdala", "Amy Cells",
            "AetherCortex --amy-cells (default 20)",
            0.0f, 200.0f, true, { amyCells.toFloat() }, { amyCells = it.toInt() }),
        Param("amy_cs_ref", "Amygdala", "Amy Cs Ref",
            "AetherCortex --amy-cs-ref (default 20)",
            0.0f, 200.0f, true, { amyCsRef.toFloat() }, { amyCsRef = it.toInt() }),
        Param("amy_w_init", "Amygdala", "Amy W Init",
            "AetherCortex --amy-w-init (default 0.1)",
            0.0f, 1.0f, false, { amyWInit }, { amyWInit = it }),
        Param("amy_w_max", "Amygdala", "Amy W Max",
            "AetherCortex --amy-w-max (default 1.0)",
            0.0f, 10.0f, false, { amyWMax }, { amyWMax = it }),
        Param("amy_ctx_density", "Amygdala", "Amy Ctx Density",
            "AetherCortex --amy-ctx-density (default 0.15)",
            0.0f, 1.5f, false, { amyCtxDensity }, { amyCtxDensity = it }),
        Param("amy_trace_tau_ms", "Amygdala", "Amy Trace Tau Ms",
            "AetherCortex --amy-trace-tau-ms (default 200.0)",
            0.0f, 2000.0f, false, { amyTraceTauMs }, { amyTraceTauMs = it }),
        Param("amy_tau_exc_ms", "Amygdala", "Amy Tau Exc Ms",
            "AetherCortex --amy-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { amyTauExcMs }, { amyTauExcMs = it }),
        Param("amy_tau_inh_ms", "Amygdala", "Amy Tau Inh Ms",
            "AetherCortex --amy-tau-inh-ms (default 10.0)",
            0.0f, 100.0f, false, { amyTauInhMs }, { amyTauInhMs = it }),
        Param("amy_cs_fear", "Amygdala", "Amy Cs Fear",
            "AetherCortex --amy-cs-fear (default 140.0)",
            0.0f, 1400.0f, false, { amyCsFear }, { amyCsFear = it }),
        Param("amy_us_fear", "Amygdala", "Amy Us Fear",
            "AetherCortex --amy-us-fear (default 60.0)",
            0.0f, 600.0f, false, { amyUsFear }, { amyUsFear = it }),
        Param("amy_ext_fear", "Amygdala", "Amy Ext Fear",
            "AetherCortex --amy-ext-fear (default 300.0)",
            0.0f, 3000.0f, false, { amyExtFear }, { amyExtFear = it }),
        Param("amy_il_ext", "Amygdala", "Amy Il Ext",
            "AetherCortex --amy-il-ext (default 1500.0)",
            0.0f, 15000.0f, false, { amyIlExt }, { amyIlExt = it }),
        Param("amy_fear_cel", "Amygdala", "Amy Fear Cel",
            "AetherCortex --amy-fear-cel (default 600.0)",
            0.0f, 6000.0f, false, { amyFearCel }, { amyFearCel = it }),
        Param("amy_on_off", "Amygdala", "Amy On Off",
            "AetherCortex --amy-on-off (default 300.0)",
            0.0f, 3000.0f, false, { amyOnOff }, { amyOnOff = it }),
        Param("amy_fear_cem", "Amygdala", "Amy Fear Cem",
            "AetherCortex --amy-fear-cem (default 600.0)",
            0.0f, 6000.0f, false, { amyFearCem }, { amyFearCem = it }),
        Param("amy_off_cem", "Amygdala", "Amy Off Cem",
            "AetherCortex --amy-off-cem (default 300.0)",
            0.0f, 3000.0f, false, { amyOffCem }, { amyOffCem = it }),
        Param("amy_itc_cem", "Amygdala", "Amy Itc Cem",
            "AetherCortex --amy-itc-cem (default 1000.0)",
            0.0f, 10000.0f, false, { amyItcCem }, { amyItcCem = it }),
        Param("amy_il_itc", "Amygdala", "Amy Il Itc",
            "AetherCortex --amy-il-itc (default 1500.0)",
            0.0f, 15000.0f, false, { amyIlItc }, { amyIlItc = it }),
        Param("amy_ext_itc", "Amygdala", "Amy Ext Itc",
            "AetherCortex --amy-ext-itc (default 300.0)",
            0.0f, 3000.0f, false, { amyExtItc }, { amyExtItc = it }),
        Param("amy_cs_il", "Amygdala", "Amy Cs Il",
            "AetherCortex --amy-cs-il (default 140.0)",
            0.0f, 1400.0f, false, { amyCsIl }, { amyCsIl = it }),
        Param("amy_ctx_il", "Amygdala", "Amy Ctx Il",
            "AetherCortex --amy-ctx-il (default 30.0)",
            0.0f, 300.0f, false, { amyCtxIl }, { amyCtxIl = it }),
        Param("amy_bias_bla", "Amygdala", "Amy Bias Bla",
            "AetherCortex --amy-bias-bla (default 40.0)",
            0.0f, 400.0f, false, { amyBiasBla }, { amyBiasBla = it }),
        Param("amy_bias_cea", "Amygdala", "Amy Bias Cea",
            "AetherCortex --amy-bias-cea (default 30.0)",
            0.0f, 300.0f, false, { amyBiasCea }, { amyBiasCea = it }),
        Param("amy_bias_cel_off", "Amygdala", "Amy Bias Cel Off",
            "AetherCortex --amy-bias-cel-off (default 80.0)",
            0.0f, 800.0f, false, { amyBiasCelOff }, { amyBiasCelOff = it }),
        Param("amy_bias_cem", "Amygdala", "Amy Bias Cem",
            "AetherCortex --amy-bias-cem (default 60.0)",
            0.0f, 600.0f, false, { amyBiasCem }, { amyBiasCem = it }),
        Param("amy_bias_il", "Amygdala", "Amy Bias Il",
            "AetherCortex --amy-bias-il (default 30.0)",
            0.0f, 300.0f, false, { amyBiasIl }, { amyBiasIl = it }),
        Param("amy_cem_expectation", "Amygdala", "Amy Cem Expectation",
            "AetherCortex --amy-cem-expectation (default 30.0)",
            0.0f, 300.0f, false, { amyCemExpectation }, { amyCemExpectation = it }),
        Param("amy_il_eligible", "Amygdala", "Amy Il Eligible",
            "AetherCortex --amy-il-eligible (default 0.3)",
            0.0f, 3.0f, false, { amyIlEligible }, { amyIlEligible = it }),
        Param("amy_fear_rate", "Amygdala", "Amy Fear Rate",
            "AetherCortex --amy-fear-rate (default 0.05)",
            0.0f, 1.0f, false, { amyFearRate }, { amyFearRate = it }),
        Param("amy_ext_rate", "Amygdala", "Amy Ext Rate",
            "AetherCortex --amy-ext-rate (default 0.002)",
            0.0f, 1.0f, false, { amyExtRate }, { amyExtRate = it }),
        Param("amy_ext_tau_ms", "Amygdala", "Amy Ext Tau Ms",
            "AetherCortex --amy-ext-tau-ms (default 864000000.0)",
            0.0f, 8640000000.0f, false, { amyExtTauMs }, { amyExtTauMs = it }),
        Param("amy_cem_max_hz", "Amygdala", "Amy Cem Max Hz",
            "AetherCortex --amy-cem-max-hz (default 40.0)",
            0.0f, 400.0f, false, { amyCemMaxHz }, { amyCemMaxHz = it }),
        Param("amy_cs_hz", "Amygdala", "Amy Cs Hz",
            "AetherCortex --amy-cs-hz (default 20.0)",
            0.0f, 200.0f, false, { amyCsHz }, { amyCsHz = it }),
        Param("amy_us_steps", "Amygdala", "Amy Us Steps",
            "AetherCortex --amy-us-steps (default 50)",
            0.0f, 500.0f, true, { amyUsSteps.toFloat() }, { amyUsSteps = it.toInt() }),
        Param("amy_us_threshold", "Amygdala", "Amy Us Threshold",
            "AetherCortex --amy-us-threshold (default 0.3)",
            0.0f, 3.0f, false, { amyUsThreshold }, { amyUsThreshold = it }),
        Param("amy_us_gain", "Amygdala", "Amy Us Gain",
            "AetherCortex --amy-us-gain (default 1.5)",
            0.0f, 15.0f, false, { amyUsGain }, { amyUsGain = it }),
        Param("amy_ne_gain", "Amygdala", "Amy Ne Gain",
            "AetherCortex --amy-ne-gain (default 0.5)",
            0.0f, 5.0f, false, { amyNeGain }, { amyNeGain = it }),
        Param("pfc_cells", "Prefrontal and salience networks", "Pfc Cells",
            "AetherCortex --pfc-cells (default 20)",
            0.0f, 200.0f, true, { pfcCells.toFloat() }, { pfcCells = it.toInt() }),
        Param("pfc_bias", "Prefrontal and salience networks", "Pfc Bias",
            "AetherCortex --pfc-bias (default 30.0)",
            0.0f, 300.0f, false, { pfcBias }, { pfcBias = it }),
        Param("ofc_rate", "Prefrontal and salience networks", "Ofc Rate",
            "AetherCortex --ofc-rate (default 0.1)",
            0.0f, 1.0f, false, { ofcRate }, { ofcRate = it }),
        Param("ofc_drive", "Prefrontal and salience networks", "Ofc Drive",
            "AetherCortex --ofc-drive (default 150.0)",
            0.0f, 1500.0f, false, { ofcDrive }, { ofcDrive = it }),
        Param("acc_conflict_drive", "Prefrontal and salience networks", "Acc Conflict Drive",
            "AetherCortex --acc-conflict-drive (default 400.0)",
            0.0f, 4000.0f, false, { accConflictDrive }, { accConflictDrive = it }),
        Param("acc_error_drive", "Prefrontal and salience networks", "Acc Error Drive",
            "AetherCortex --acc-error-drive (default 200.0)",
            0.0f, 2000.0f, false, { accErrorDrive }, { accErrorDrive = it }),
        Param("vmpfc_drive", "Prefrontal and salience networks", "Vmpfc Drive",
            "AetherCortex --vmpfc-drive (default 150.0)",
            0.0f, 1500.0f, false, { vmpfcDrive }, { vmpfcDrive = it }),
        Param("vmpfc_threat", "Prefrontal and salience networks", "Vmpfc Threat",
            "AetherCortex --vmpfc-threat (default 1.0)",
            0.0f, 10.0f, false, { vmpfcThreat }, { vmpfcThreat = it }),
        Param("acc_max_hz", "Prefrontal and salience networks", "Acc Max Hz",
            "AetherCortex --acc-max-hz (default 40.0)",
            0.0f, 400.0f, false, { accMaxHz }, { accMaxHz = it }),
        Param("acc_test_inhibition", "Prefrontal and salience networks", "Acc Test Inhibition",
            "AetherCortex --acc-test-inhibition (default 0.02)",
            0.0f, 1.0f, false, { accTestInhibition }, { accTestInhibition = it }),
        Param("acc_ne_gain", "Prefrontal and salience networks", "Acc Ne Gain",
            "AetherCortex --acc-ne-gain (default 0.5)",
            0.0f, 5.0f, false, { accNeGain }, { accNeGain = it }),
        Param("acc_stn_gain", "Prefrontal and salience networks", "Acc Stn Gain",
            "AetherCortex --acc-stn-gain (default 0.3)",
            0.0f, 3.0f, false, { accStnGain }, { accStnGain = it }),
        Param("sal_cells", "Prefrontal and salience networks", "Sal Cells",
            "AetherCortex --sal-cells (default 20)",
            0.0f, 200.0f, true, { salCells.toFloat() }, { salCells = it.toInt() }),
        Param("sal_bias_ai", "Prefrontal and salience networks", "Sal Bias Ai",
            "AetherCortex --sal-bias-ai (default 30.0)",
            0.0f, 300.0f, false, { salBiasAi }, { salBiasAi = it }),
        Param("sal_bias_cen", "Prefrontal and salience networks", "Sal Bias Cen",
            "AetherCortex --sal-bias-cen (default 40.0)",
            0.0f, 400.0f, false, { salBiasCen }, { salBiasCen = it }),
        Param("sal_bias_dmn", "Prefrontal and salience networks", "Sal Bias Dmn",
            "AetherCortex --sal-bias-dmn (default 110.0)",
            0.0f, 1100.0f, false, { salBiasDmn }, { salBiasDmn = it }),
        Param("sal_event_drive", "Prefrontal and salience networks", "Sal Event Drive",
            "AetherCortex --sal-event-drive (default 250.0)",
            0.0f, 2500.0f, false, { salEventDrive }, { salEventDrive = it }),
        Param("sal_task_drive", "Prefrontal and salience networks", "Sal Task Drive",
            "AetherCortex --sal-task-drive (default 100.0)",
            0.0f, 1000.0f, false, { salTaskDrive }, { salTaskDrive = it }),
        Param("sal_ai_cen", "Prefrontal and salience networks", "Sal Ai Cen",
            "AetherCortex --sal-ai-cen (default 1500.0)",
            0.0f, 15000.0f, false, { salAiCen }, { salAiCen = it }),
        Param("sal_ai_inh", "Prefrontal and salience networks", "Sal Ai Inh",
            "AetherCortex --sal-ai-inh (default 3000.0)",
            0.0f, 30000.0f, false, { salAiInh }, { salAiInh = it }),
        Param("sal_cen_inh", "Prefrontal and salience networks", "Sal Cen Inh",
            "AetherCortex --sal-cen-inh (default 3000.0)",
            0.0f, 30000.0f, false, { salCenInh }, { salCenInh = it }),
        Param("sal_dmn_inh", "Prefrontal and salience networks", "Sal Dmn Inh",
            "AetherCortex --sal-dmn-inh (default 3000.0)",
            0.0f, 30000.0f, false, { salDmnInh }, { salDmnInh = it }),
        Param("sal_inh_dmn", "Prefrontal and salience networks", "Sal Inh Dmn",
            "AetherCortex --sal-inh-dmn (default 300.0)",
            0.0f, 3000.0f, false, { salInhDmn }, { salInhDmn = it }),
        Param("sal_inh_cen", "Prefrontal and salience networks", "Sal Inh Cen",
            "AetherCortex --sal-inh-cen (default 200.0)",
            0.0f, 2000.0f, false, { salInhCen }, { salInhCen = it }),
        Param("sal_tau_inh_ms", "Prefrontal and salience networks", "Sal Tau Inh Ms",
            "AetherCortex --sal-tau-inh-ms (default 20.0)",
            0.0f, 200.0f, false, { salTauInhMs }, { salTauInhMs = it }),
        Param("pfc_choice_gain", "Prefrontal and salience networks", "Pfc Choice Gain",
            "AetherCortex --pfc-choice-gain (default 10.0)",
            0.0f, 100.0f, false, { pfcChoiceGain }, { pfcChoiceGain = it }),
        Param("sal_acc", "Prefrontal and salience networks", "Sal Acc",
            "AetherCortex --sal-acc (default 0.5)",
            0.0f, 5.0f, false, { salAcc }, { salAcc = it }),
        Param("sal_task_ref", "Prefrontal and salience networks", "Sal Task Ref",
            "AetherCortex --sal-task-ref (default 0.05)",
            0.0f, 1.0f, false, { salTaskRef }, { salTaskRef = it }),
        Param("sal_event_steps", "Prefrontal and salience networks", "Sal Event Steps",
            "AetherCortex --sal-event-steps (default 100)",
            0.0f, 1000.0f, true, { salEventSteps.toFloat() }, { salEventSteps = it.toInt() }),
        Param("sensory_resolution", "Retina and visual cortex", "Sensory Resolution",
            "AetherCortex --sensory-resolution (default 128)",
            0.0f, 1280.0f, true, { sensoryResolution.toFloat() }, { sensoryResolution = it.toInt() }),
        Param("ret_l_fraction", "Retina and visual cortex", "Ret L Fraction",
            "AetherCortex --ret-l-fraction (default 0.6)",
            0.0f, 6.0f, false, { retLFraction }, { retLFraction = it }),
        Param("ret_lr", "Retina and visual cortex", "Ret Lr",
            "AetherCortex --ret-lr (default 0.63)",
            0.0f, 6.3f, false, { retLr }, { retLr = it }),
        Param("ret_mr", "Retina and visual cortex", "Ret Mr",
            "AetherCortex --ret-mr (default 0.31)",
            0.0f, 3.1f, false, { retMr }, { retMr = it }),
        Param("ret_adapt_tau_ms", "Retina and visual cortex", "Ret Adapt Tau Ms",
            "AetherCortex --ret-adapt-tau-ms (default 200.0)",
            0.0f, 2000.0f, false, { retAdaptTauMs }, { retAdaptTauMs = it }),
        Param("ret_adapt_init", "Retina and visual cortex", "Ret Adapt Init",
            "AetherCortex --ret-adapt-init (default 0.5)",
            0.0f, 5.0f, false, { retAdaptInit }, { retAdaptInit = it }),
        Param("ret_sigma0", "Retina and visual cortex", "Ret Sigma0",
            "AetherCortex --ret-sigma0 (default 0.05)",
            0.0f, 1.0f, false, { retSigma0 }, { retSigma0 = it }),
        Param("ret_sigma_mc", "Retina and visual cortex", "Ret Sigma Mc",
            "AetherCortex --ret-sigma-mc (default 0.0)",
            0.0f, 1.0f, false, { retSigmaMc }, { retSigmaMc = it }),
        Param("ret_sigma_ms", "Retina and visual cortex", "Ret Sigma Ms",
            "AetherCortex --ret-sigma-ms (default 2.0)",
            0.0f, 20.0f, false, { retSigmaMs }, { retSigmaMs = it }),
        Param("ret_parvo_tau_ms", "Retina and visual cortex", "Ret Parvo Tau Ms",
            "AetherCortex --ret-parvo-tau-ms (default 15.0)",
            0.0f, 150.0f, false, { retParvoTauMs }, { retParvoTauMs = it }),
        Param("ret_sigma_pc", "Retina and visual cortex", "Ret Sigma Pc",
            "AetherCortex --ret-sigma-pc (default 1.0)",
            0.0f, 10.0f, false, { retSigmaPc }, { retSigmaPc = it }),
        Param("ret_sigma_ps", "Retina and visual cortex", "Ret Sigma Ps",
            "AetherCortex --ret-sigma-ps (default 4.0)",
            0.0f, 40.0f, false, { retSigmaPs }, { retSigmaPs = it }),
        Param("ret_magno_fast_ms", "Retina and visual cortex", "Ret Magno Fast Ms",
            "AetherCortex --ret-magno-fast-ms (default 10.0)",
            0.0f, 100.0f, false, { retMagnoFastMs }, { retMagnoFastMs = it }),
        Param("ret_magno_slow_ms", "Retina and visual cortex", "Ret Magno Slow Ms",
            "AetherCortex --ret-magno-slow-ms (default 60.0)",
            0.0f, 600.0f, false, { retMagnoSlowMs }, { retMagnoSlowMs = it }),
        Param("ret_magno_sustain", "Retina and visual cortex", "Ret Magno Sustain",
            "AetherCortex --ret-magno-sustain (default 0.85)",
            0.0f, 8.5f, false, { retMagnoSustain }, { retMagnoSustain = it }),
        Param("ret_magno_c50", "Retina and visual cortex", "Ret Magno C50",
            "AetherCortex --ret-magno-c50 (default 0.02)",
            0.0f, 1.0f, false, { retMagnoC50 }, { retMagnoC50 = it }),
        Param("ret_gain_p", "Retina and visual cortex", "Ret Gain P",
            "AetherCortex --ret-gain-p (default 1500.0)",
            0.0f, 15000.0f, false, { retGainP }, { retGainP = it }),
        Param("ret_gain_m", "Retina and visual cortex", "Ret Gain M",
            "AetherCortex --ret-gain-m (default 150.0)",
            0.0f, 1500.0f, false, { retGainM }, { retGainM = it }),
        Param("ret_tonic", "Retina and visual cortex", "Ret Tonic",
            "AetherCortex --ret-tonic (default 34.0)",
            0.0f, 340.0f, false, { retTonic }, { retTonic = it }),
        Param("v1_stride", "Retina and visual cortex", "V1 Stride",
            "AetherCortex --v1-stride (default 4)",
            0.0f, 40.0f, true, { v1Stride.toFloat() }, { v1Stride = it.toInt() }),
        Param("v1_orientations", "Retina and visual cortex", "V1 Orientations",
            "AetherCortex --v1-orientations (default 8)",
            0.0f, 80.0f, true, { v1Orientations.toFloat() }, { v1Orientations = it.toInt() }),
        Param("v1_rf_size", "Retina and visual cortex", "V1 Rf Size",
            "AetherCortex --v1-rf-size (default 15)",
            0.0f, 150.0f, true, { v1RfSize.toFloat() }, { v1RfSize = it.toInt() }),
        Param("v1_wavelength", "Retina and visual cortex", "V1 Wavelength",
            "AetherCortex --v1-wavelength (default 8.0)",
            0.0f, 80.0f, false, { v1Wavelength }, { v1Wavelength = it }),
        Param("v1_sigma", "Retina and visual cortex", "V1 Sigma",
            "AetherCortex --v1-sigma (default 3.0)",
            0.0f, 30.0f, false, { v1Sigma }, { v1Sigma = it }),
        Param("v1_aspect", "Retina and visual cortex", "V1 Aspect",
            "AetherCortex --v1-aspect (default 0.5)",
            0.0f, 5.0f, false, { v1Aspect }, { v1Aspect = it }),
        Param("v1_w_lgn", "Retina and visual cortex", "V1 W Lgn",
            "AetherCortex --v1-w-lgn (default 400.0)",
            0.0f, 4000.0f, false, { v1WLgn }, { v1WLgn = it }),
        Param("v1_w_lgn_inh", "Retina and visual cortex", "V1 W Lgn Inh",
            "AetherCortex --v1-w-lgn-inh (default 400.0)",
            0.0f, 4000.0f, false, { v1WLgnInh }, { v1WLgnInh = it }),
        Param("v1_w_push_pull", "Retina and visual cortex", "V1 W Push Pull",
            "AetherCortex --v1-w-push-pull (default 150.0)",
            0.0f, 1500.0f, false, { v1WPushPull }, { v1WPushPull = it }),
        Param("v1_tonic", "Retina and visual cortex", "V1 Tonic",
            "AetherCortex --v1-tonic (default 0.0)",
            0.0f, 1.0f, false, { v1Tonic }, { v1Tonic = it }),
        Param("v1_tonic_inh", "Retina and visual cortex", "V1 Tonic Inh",
            "AetherCortex --v1-tonic-inh (default 0.0)",
            0.0f, 1.0f, false, { v1TonicInh }, { v1TonicInh = it }),
        Param("v1_tau_exc_ms", "Retina and visual cortex", "V1 Tau Exc Ms",
            "AetherCortex --v1-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { v1TauExcMs }, { v1TauExcMs = it }),
        Param("v1_tau_inh_ms", "Retina and visual cortex", "V1 Tau Inh Ms",
            "AetherCortex --v1-tau-inh-ms (default 8.0)",
            0.0f, 80.0f, false, { v1TauInhMs }, { v1TauInhMs = it }),
        Param("v1_complex_radius", "Retina and visual cortex", "V1 Complex Radius",
            "AetherCortex --v1-complex-radius (default 1)",
            0.0f, 10.0f, true, { v1ComplexRadius.toFloat() }, { v1ComplexRadius = it.toInt() }),
        Param("v1_w_complex", "Retina and visual cortex", "V1 W Complex",
            "AetherCortex --v1-w-complex (default 25.0)",
            0.0f, 250.0f, false, { v1WComplex }, { v1WComplex = it }),
        Param("v1_horiz_radius", "Retina and visual cortex", "V1 Horiz Radius",
            "AetherCortex --v1-horiz-radius (default 3)",
            0.0f, 30.0f, true, { v1HorizRadius.toFloat() }, { v1HorizRadius = it.toInt() }),
        Param("v1_horiz_sigma", "Retina and visual cortex", "V1 Horiz Sigma",
            "AetherCortex --v1-horiz-sigma (default 1.5)",
            0.0f, 15.0f, false, { v1HorizSigma }, { v1HorizSigma = it }),
        Param("v1_horiz_power", "Retina and visual cortex", "V1 Horiz Power",
            "AetherCortex --v1-horiz-power (default 4.0)",
            0.0f, 40.0f, false, { v1HorizPower }, { v1HorizPower = it }),
        Param("v1_w_horiz", "Retina and visual cortex", "V1 W Horiz",
            "AetherCortex --v1-w-horiz (default 30.0)",
            0.0f, 300.0f, false, { v1WHoriz }, { v1WHoriz = it }),
        Param("v1_w_horiz_complex", "Retina and visual cortex", "V1 W Horiz Complex",
            "AetherCortex --v1-w-horiz-complex (default 30.0)",
            0.0f, 300.0f, false, { v1WHorizComplex }, { v1WHorizComplex = it }),
        Param("vis_tau_exc_ms", "Retina and visual cortex", "Vis Tau Exc Ms",
            "AetherCortex --vis-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { visTauExcMs }, { visTauExcMs = it }),
        Param("vis_tau_inh_ms", "Retina and visual cortex", "Vis Tau Inh Ms",
            "AetherCortex --vis-tau-inh-ms (default 8.0)",
            0.0f, 80.0f, false, { visTauInhMs }, { visTauInhMs = it }),
        Param("v2_pool_radius", "Retina and visual cortex", "V2 Pool Radius",
            "AetherCortex --v2-pool-radius (default 1)",
            0.0f, 10.0f, true, { v2PoolRadius.toFloat() }, { v2PoolRadius = it.toInt() }),
        Param("v2_w_pool", "Retina and visual cortex", "V2 W Pool",
            "AetherCortex --v2-w-pool (default 300.0)",
            0.0f, 3000.0f, false, { v2WPool }, { v2WPool = it }),
        Param("v2_w_conj", "Retina and visual cortex", "V2 W Conj",
            "AetherCortex --v2-w-conj (default 200.0)",
            0.0f, 2000.0f, false, { v2WConj }, { v2WConj = it }),
        Param("v2_w_ffi", "Retina and visual cortex", "V2 W Ffi",
            "AetherCortex --v2-w-ffi (default 20.0)",
            0.0f, 200.0f, false, { v2WFfi }, { v2WFfi = it }),
        Param("v2_tonic", "Retina and visual cortex", "V2 Tonic",
            "AetherCortex --v2-tonic (default 0.0)",
            0.0f, 1.0f, false, { v2Tonic }, { v2Tonic = it }),
        Param("v4_features", "Retina and visual cortex", "V4 Features",
            "AetherCortex --v4-features (default 32)",
            0.0f, 320.0f, true, { v4Features.toFloat() }, { v4Features = it.toInt() }),
    )

    private fun params4(): List<Param> = listOf(
        Param("v4_w_in", "Retina and visual cortex", "V4 W In",
            "AetherCortex --v4-w-in (default 300.0)",
            0.0f, 3000.0f, false, { v4WIn }, { v4WIn = it }),
        Param("v4_w_inh", "Retina and visual cortex", "V4 W Inh",
            "AetherCortex --v4-w-inh (default 80.0)",
            0.0f, 800.0f, false, { v4WInh }, { v4WInh = it }),
        Param("v4_w_e_i", "Retina and visual cortex", "V4 W E I",
            "AetherCortex --v4-w-e-i (default 20.0)",
            0.0f, 200.0f, false, { v4WEI }, { v4WEI = it }),
        Param("v4_tonic", "Retina and visual cortex", "V4 Tonic",
            "AetherCortex --v4-tonic (default 0.0)",
            0.0f, 1.0f, false, { v4Tonic }, { v4Tonic = it }),
        Param("v4_ffi", "Retina and visual cortex", "V4 Ffi",
            "AetherCortex --v4-ffi (default 0.8)",
            0.0f, 8.0f, false, { v4Ffi }, { v4Ffi = it }),
        Param("v4_sigma", "Retina and visual cortex", "V4 Sigma",
            "AetherCortex --v4-sigma (default 0.002)",
            0.0f, 1.0f, false, { v4Sigma }, { v4Sigma = it }),
        Param("v4_pool_radius", "Retina and visual cortex", "V4 Pool Radius",
            "AetherCortex --v4-pool-radius (default 0)",
            0.0f, 1.0f, true, { v4PoolRadius.toFloat() }, { v4PoolRadius = it.toInt() }),
        Param("v4_learning_rate", "Retina and visual cortex", "V4 Learning Rate",
            "AetherCortex --v4-learning-rate (default 0.2)",
            0.0f, 2.0f, false, { v4LearningRate }, { v4LearningRate = it }),
        Param("v4_winners", "Retina and visual cortex", "V4 Winners",
            "AetherCortex --v4-winners (default 2)",
            0.0f, 20.0f, true, { v4Winners.toFloat() }, { v4Winners = it.toInt() }),
        Param("it_pool_sites", "Retina and visual cortex", "It Pool Sites",
            "AetherCortex --it-pool-sites (default 8)",
            0.0f, 80.0f, true, { itPoolSites.toFloat() }, { itPoolSites = it.toInt() }),
        Param("it_w_in", "Retina and visual cortex", "It W In",
            "AetherCortex --it-w-in (default 1000.0)",
            0.0f, 10000.0f, false, { itWIn }, { itWIn = it }),
        Param("it_theta", "Retina and visual cortex", "It Theta",
            "AetherCortex --it-theta (default 0.2)",
            0.0f, 2.0f, false, { itTheta }, { itTheta = it }),
        Param("it_sigma", "Retina and visual cortex", "It Sigma",
            "AetherCortex --it-sigma (default 0.02)",
            0.0f, 1.0f, false, { itSigma }, { itSigma = it }),
        Param("it_inh_cells", "Retina and visual cortex", "It Inh Cells",
            "AetherCortex --it-inh-cells (default 20)",
            0.0f, 200.0f, true, { itInhCells.toFloat() }, { itInhCells = it.toInt() }),
        Param("it_w_inh", "Retina and visual cortex", "It W Inh",
            "AetherCortex --it-w-inh (default 600.0)",
            0.0f, 6000.0f, false, { itWInh }, { itWInh = it }),
        Param("it_w_e_i", "Retina and visual cortex", "It W E I",
            "AetherCortex --it-w-e-i (default 2.0)",
            0.0f, 20.0f, false, { itWEI }, { itWEI = it }),
        Param("it_tonic", "Retina and visual cortex", "It Tonic",
            "AetherCortex --it-tonic (default 0.0)",
            0.0f, 1.0f, false, { itTonic }, { itTonic = it }),
        Param("it_trace_eta", "Retina and visual cortex", "It Trace Eta",
            "AetherCortex --it-trace-eta (default 0.8)",
            0.0f, 8.0f, false, { itTraceEta }, { itTraceEta = it }),
        Param("it_learning_rate", "Retina and visual cortex", "It Learning Rate",
            "AetherCortex --it-learning-rate (default 0.2)",
            0.0f, 2.0f, false, { itLearningRate }, { itLearningRate = it }),
        Param("it_winners", "Retina and visual cortex", "It Winners",
            "AetherCortex --it-winners (default 4)",
            0.0f, 40.0f, true, { itWinners.toFloat() }, { itWinners = it.toInt() }),
        Param("it_mean_rate", "Retina and visual cortex", "It Mean Rate",
            "AetherCortex --it-mean-rate (default 0.05)",
            0.0f, 1.0f, false, { itMeanRate }, { itMeanRate = it }),
        Param("mt_directions", "Dorsal stream and eye movements", "Mt Directions",
            "AetherCortex --mt-directions (default 8)",
            0.0f, 80.0f, true, { mtDirections.toFloat() }, { mtDirections = it.toInt() }),
        Param("ds_distance", "Dorsal stream and eye movements", "Ds Distance",
            "AetherCortex --ds-distance (default 1)",
            0.0f, 10.0f, true, { dsDistance.toFloat() }, { dsDistance = it.toInt() }),
        Param("ds_fast_ms", "Dorsal stream and eye movements", "Ds Fast Ms",
            "AetherCortex --ds-fast-ms (default 5.0)",
            0.0f, 50.0f, false, { dsFastMs }, { dsFastMs = it }),
        Param("ds_slow_ms", "Dorsal stream and eye movements", "Ds Slow Ms",
            "AetherCortex --ds-slow-ms (default 30.0)",
            0.0f, 300.0f, false, { dsSlowMs }, { dsSlowMs = it }),
        Param("ds_ref_hz", "Dorsal stream and eye movements", "Ds Ref Hz",
            "AetherCortex --ds-ref-hz (default 100.0)",
            0.0f, 1000.0f, false, { dsRefHz }, { dsRefHz = it }),
        Param("ds_pool_radius", "Dorsal stream and eye movements", "Ds Pool Radius",
            "AetherCortex --ds-pool-radius (default 1)",
            0.0f, 10.0f, true, { dsPoolRadius.toFloat() }, { dsPoolRadius = it.toInt() }),
        Param("ds_w", "Dorsal stream and eye movements", "Ds W",
            "AetherCortex --ds-w (default 30.0)",
            0.0f, 300.0f, false, { dsW }, { dsW = it }),
        Param("ds_tonic", "Dorsal stream and eye movements", "Ds Tonic",
            "AetherCortex --ds-tonic (default 0.0)",
            0.0f, 1.0f, false, { dsTonic }, { dsTonic = it }),
        Param("mt_pool_radius", "Dorsal stream and eye movements", "Mt Pool Radius",
            "AetherCortex --mt-pool-radius (default 2)",
            0.0f, 20.0f, true, { mtPoolRadius.toFloat() }, { mtPoolRadius = it.toInt() }),
        Param("mt_w", "Dorsal stream and eye movements", "Mt W",
            "AetherCortex --mt-w (default 60.0)",
            0.0f, 600.0f, false, { mtW }, { mtW = it }),
        Param("mt_w_opponent", "Dorsal stream and eye movements", "Mt W Opponent",
            "AetherCortex --mt-w-opponent (default 40.0)",
            0.0f, 400.0f, false, { mtWOpponent }, { mtWOpponent = it }),
        Param("mt_tonic", "Dorsal stream and eye movements", "Mt Tonic",
            "AetherCortex --mt-tonic (default 0.0)",
            0.0f, 1.0f, false, { mtTonic }, { mtTonic = it }),
        Param("mst_w", "Dorsal stream and eye movements", "Mst W",
            "AetherCortex --mst-w (default 3000.0)",
            0.0f, 30000.0f, false, { mstW }, { mstW = it }),
        Param("mst_w_inh", "Dorsal stream and eye movements", "Mst W Inh",
            "AetherCortex --mst-w-inh (default 2000.0)",
            0.0f, 20000.0f, false, { mstWInh }, { mstWInh = it }),
        Param("ppc_surround_sigma", "Dorsal stream and eye movements", "Ppc Surround Sigma",
            "AetherCortex --ppc-surround-sigma (default 1.5)",
            0.0f, 15.0f, false, { ppcSurroundSigma }, { ppcSurroundSigma = it }),
        Param("ppc_surround_weight", "Dorsal stream and eye movements", "Ppc Surround Weight",
            "AetherCortex --ppc-surround-weight (default 1.0)",
            0.0f, 10.0f, false, { ppcSurroundWeight }, { ppcSurroundWeight = it }),
        Param("ppc_floor", "Dorsal stream and eye movements", "Ppc Floor",
            "AetherCortex --ppc-floor (default 4.0)",
            0.0f, 40.0f, false, { ppcFloor }, { ppcFloor = it }),
        Param("ppc_floor_motion", "Dorsal stream and eye movements", "Ppc Floor Motion",
            "AetherCortex --ppc-floor-motion (default 10.0)",
            0.0f, 100.0f, false, { ppcFloorMotion }, { ppcFloorMotion = it }),
        Param("ppc_local_max", "Dorsal stream and eye movements", "Ppc Local Max",
            "AetherCortex --ppc-local-max (default 0.2)",
            0.0f, 2.0f, false, { ppcLocalMax }, { ppcLocalMax = it }),
        Param("ppc_gain_lum", "Dorsal stream and eye movements", "Ppc Gain Lum",
            "AetherCortex --ppc-gain-lum (default 1.0)",
            0.0f, 10.0f, false, { ppcGainLum }, { ppcGainLum = it }),
        Param("ppc_gain_orient", "Dorsal stream and eye movements", "Ppc Gain Orient",
            "AetherCortex --ppc-gain-orient (default 1.0)",
            0.0f, 10.0f, false, { ppcGainOrient }, { ppcGainOrient = it }),
        Param("ppc_gain_motion", "Dorsal stream and eye movements", "Ppc Gain Motion",
            "AetherCortex --ppc-gain-motion (default 1.0)",
            0.0f, 10.0f, false, { ppcGainMotion }, { ppcGainMotion = it }),
        Param("lip_inh_cells", "Dorsal stream and eye movements", "Lip Inh Cells",
            "AetherCortex --lip-inh-cells (default 20)",
            0.0f, 200.0f, true, { lipInhCells.toFloat() }, { lipInhCells = it.toInt() }),
        Param("lip_w_in", "Dorsal stream and eye movements", "Lip W In",
            "AetherCortex --lip-w-in (default 400.0)",
            0.0f, 4000.0f, false, { lipWIn }, { lipWIn = it }),
        Param("lip_priority_floor", "Dorsal stream and eye movements", "Lip Priority Floor",
            "AetherCortex --lip-priority-floor (default 0.3)",
            0.0f, 3.0f, false, { lipPriorityFloor }, { lipPriorityFloor = it }),
        Param("lip_local_sigma", "Dorsal stream and eye movements", "Lip Local Sigma",
            "AetherCortex --lip-local-sigma (default 1.0)",
            0.0f, 10.0f, false, { lipLocalSigma }, { lipLocalSigma = it }),
        Param("lip_w_local", "Dorsal stream and eye movements", "Lip W Local",
            "AetherCortex --lip-w-local (default 20.0)",
            0.0f, 200.0f, false, { lipWLocal }, { lipWLocal = it }),
        Param("lip_w_inh", "Dorsal stream and eye movements", "Lip W Inh",
            "AetherCortex --lip-w-inh (default 200.0)",
            0.0f, 2000.0f, false, { lipWInh }, { lipWInh = it }),
        Param("lip_w_e_i", "Dorsal stream and eye movements", "Lip W E I",
            "AetherCortex --lip-w-e-i (default 2.0)",
            0.0f, 20.0f, false, { lipWEI }, { lipWEI = it }),
        Param("lip_w_ior", "Dorsal stream and eye movements", "Lip W Ior",
            "AetherCortex --lip-w-ior (default 30.0)",
            0.0f, 300.0f, false, { lipWIor }, { lipWIor = it }),
        Param("lip_ior_depth", "Dorsal stream and eye movements", "Lip Ior Depth",
            "AetherCortex --lip-ior-depth (default 1.0)",
            0.0f, 10.0f, false, { lipIorDepth }, { lipIorDepth = it }),
        Param("lip_tonic", "Dorsal stream and eye movements", "Lip Tonic",
            "AetherCortex --lip-tonic (default -100.0)",
            -1000.0f, 1.0f, false, { lipTonic }, { lipTonic = it }),
        Param("fef_w_lip", "Dorsal stream and eye movements", "Fef W Lip",
            "AetherCortex --fef-w-lip (default 400.0)",
            0.0f, 4000.0f, false, { fefWLip }, { fefWLip = it }),
        Param("fef_tonic", "Dorsal stream and eye movements", "Fef Tonic",
            "AetherCortex --fef-tonic (default 0.0)",
            0.0f, 1.0f, false, { fefTonic }, { fefTonic = it }),
        Param("coll_fix_cells", "Dorsal stream and eye movements", "Coll Fix Cells",
            "AetherCortex --coll-fix-cells (default 10)",
            0.0f, 100.0f, true, { collFixCells.toFloat() }, { collFixCells = it.toInt() }),
        Param("coll_tonic", "Dorsal stream and eye movements", "Coll Tonic",
            "AetherCortex --coll-tonic (default 0.0)",
            0.0f, 1.0f, false, { collTonic }, { collTonic = it }),
        Param("coll_tau_buildup_ms", "Dorsal stream and eye movements", "Coll Tau Buildup Ms",
            "AetherCortex --coll-tau-buildup-ms (default 50.0)",
            0.0f, 500.0f, false, { collTauBuildupMs }, { collTauBuildupMs = it }),
        Param("coll_w_fef", "Dorsal stream and eye movements", "Coll W Fef",
            "AetherCortex --coll-w-fef (default 60.0)",
            0.0f, 600.0f, false, { collWFef }, { collWFef = it }),
        Param("coll_w_buildup_inh", "Dorsal stream and eye movements", "Coll W Buildup Inh",
            "AetherCortex --coll-w-buildup-inh (default 20.0)",
            0.0f, 200.0f, false, { collWBuildupInh }, { collWBuildupInh = it }),
        Param("coll_w_buildup_fix", "Dorsal stream and eye movements", "Coll W Buildup Fix",
            "AetherCortex --coll-w-buildup-fix (default 15.0)",
            0.0f, 150.0f, false, { collWBuildupFix }, { collWBuildupFix = it }),
        Param("coll_w_buildup_burst", "Dorsal stream and eye movements", "Coll W Buildup Burst",
            "AetherCortex --coll-w-buildup-burst (default 400.0)",
            0.0f, 4000.0f, false, { collWBuildupBurst }, { collWBuildupBurst = it }),
        Param("coll_w_fix_burst", "Dorsal stream and eye movements", "Coll W Fix Burst",
            "AetherCortex --coll-w-fix-burst (default 400.0)",
            0.0f, 4000.0f, false, { collWFixBurst }, { collWFixBurst = it }),
        Param("coll_fix_tonic", "Dorsal stream and eye movements", "Coll Fix Tonic",
            "AetherCortex --coll-fix-tonic (default 90.0)",
            0.0f, 900.0f, false, { collFixTonic }, { collFixTonic = it }),
        Param("coll_fix_hold", "Dorsal stream and eye movements", "Coll Fix Hold",
            "AetherCortex --coll-fix-hold (default 300.0)",
            0.0f, 3000.0f, false, { collFixHold }, { collFixHold = it }),
        Param("coll_dead_time_ms", "Dorsal stream and eye movements", "Coll Dead Time Ms",
            "AetherCortex --coll-dead-time-ms (default 150.0)",
            0.0f, 1500.0f, false, { collDeadTimeMs }, { collDeadTimeMs = it }),
        Param("coll_burst_spikes", "Dorsal stream and eye movements", "Coll Burst Spikes",
            "AetherCortex --coll-burst-spikes (default 6)",
            0.0f, 60.0f, true, { collBurstSpikes.toFloat() }, { collBurstSpikes = it.toInt() }),
        Param("coll_ior_tau_ms", "Dorsal stream and eye movements", "Coll Ior Tau Ms",
            "AetherCortex --coll-ior-tau-ms (default 1500.0)",
            0.0f, 15000.0f, false, { collIorTauMs }, { collIorTauMs = it }),
        Param("coll_ior_sigma", "Dorsal stream and eye movements", "Coll Ior Sigma",
            "AetherCortex --coll-ior-sigma (default 1.0)",
            0.0f, 10.0f, false, { collIorSigma }, { collIorSigma = it }),
        Param("saccade_window_ms", "Dorsal stream and eye movements", "Saccade Window Ms",
            "AetherCortex --saccade-window-ms (default 300)",
            0.0f, 3000.0f, true, { saccadeWindowMs.toFloat() }, { saccadeWindowMs = it.toInt() }),
        Param("aud_channels", "Auditory pathway", "Aud Channels",
            "AetherCortex --aud-channels (default 32)",
            0.0f, 320.0f, true, { audChannels.toFloat() }, { audChannels = it.toInt() }),
        Param("aud_f_lo", "Auditory pathway", "Aud F Lo",
            "AetherCortex --aud-f-lo (default 100.0)",
            0.0f, 1000.0f, false, { audFLo }, { audFLo = it }),
        Param("aud_f_hi", "Auditory pathway", "Aud F Hi",
            "AetherCortex --aud-f-hi (default 7600.0)",
            0.0f, 76000.0f, false, { audFHi }, { audFHi = it }),
        Param("aud_ref_db", "Auditory pathway", "Aud Ref Db",
            "AetherCortex --aud-ref-db (default 100.0)",
            0.0f, 1000.0f, false, { audRefDb }, { audRefDb = it }),
        Param("aud_knee_db", "Auditory pathway", "Aud Knee Db",
            "AetherCortex --aud-knee-db (default 30.0)",
            0.0f, 300.0f, false, { audKneeDb }, { audKneeDb = it }),
        Param("aud_compression", "Auditory pathway", "Aud Compression",
            "AetherCortex --aud-compression (default 0.3)",
            0.0f, 3.0f, false, { audCompression }, { audCompression = it }),
        Param("aud_ihc_lp_hz", "Auditory pathway", "Aud Ihc Lp Hz",
            "AetherCortex --aud-ihc-lp-hz (default 1500.0)",
            0.0f, 15000.0f, false, { audIhcLpHz }, { audIhcLpHz = it }),
        Param("aud_ihc_asym", "Auditory pathway", "Aud Ihc Asym",
            "AetherCortex --aud-ihc-asym (default 0.3)",
            0.0f, 3.0f, false, { audIhcAsym }, { audIhcAsym = it }),
        Param("aud_rmax", "Auditory pathway", "Aud Rmax",
            "AetherCortex --aud-rmax (default 300.0)",
            0.0f, 3000.0f, false, { audRmax }, { audRmax = it }),
        Param("aud_hsr_spont", "Auditory pathway", "Aud Hsr Spont",
            "AetherCortex --aud-hsr-spont (default 60.0)",
            0.0f, 600.0f, false, { audHsrSpont }, { audHsrSpont = it }),
        Param("aud_hsr_threshold", "Auditory pathway", "Aud Hsr Threshold",
            "AetherCortex --aud-hsr-threshold (default 0.15)",
            0.0f, 1.5f, false, { audHsrThreshold }, { audHsrThreshold = it }),
        Param("aud_lsr_spont", "Auditory pathway", "Aud Lsr Spont",
            "AetherCortex --aud-lsr-spont (default 1.0)",
            0.0f, 10.0f, false, { audLsrSpont }, { audLsrSpont = it }),
        Param("aud_lsr_threshold", "Auditory pathway", "Aud Lsr Threshold",
            "AetherCortex --aud-lsr-threshold (default 1.5)",
            0.0f, 15.0f, false, { audLsrThreshold }, { audLsrThreshold = it }),
        Param("aud_refill_ms", "Auditory pathway", "Aud Refill Ms",
            "AetherCortex --aud-refill-ms (default 40.0)",
            0.0f, 400.0f, false, { audRefillMs }, { audRefillMs = it }),
        Param("aud_depletion", "Auditory pathway", "Aud Depletion",
            "AetherCortex --aud-depletion (default 0.1)",
            0.0f, 1.0f, false, { audDepletion }, { audDepletion = it }),
        Param("aud_bushy_threshold", "Auditory pathway", "Aud Bushy Threshold",
            "AetherCortex --aud-bushy-threshold (default 80.0)",
            0.0f, 800.0f, false, { audBushyThreshold }, { audBushyThreshold = it }),
        Param("aud_stellate_hsr", "Auditory pathway", "Aud Stellate Hsr",
            "AetherCortex --aud-stellate-hsr (default 0.3)",
            0.0f, 3.0f, false, { audStellateHsr }, { audStellateHsr = it }),
        Param("aud_stellate_tau_ms", "Auditory pathway", "Aud Stellate Tau Ms",
            "AetherCortex --aud-stellate-tau-ms (default 5.0)",
            0.0f, 50.0f, false, { audStellateTauMs }, { audStellateTauMs = it }),
        Param("aud_stellate_spread", "Auditory pathway", "Aud Stellate Spread",
            "AetherCortex --aud-stellate-spread (default 0.3)",
            0.0f, 3.0f, false, { audStellateSpread }, { audStellateSpread = it }),
        Param("aud_octopus_tau_ms", "Auditory pathway", "Aud Octopus Tau Ms",
            "AetherCortex --aud-octopus-tau-ms (default 1.0)",
            0.0f, 10.0f, false, { audOctopusTauMs }, { audOctopusTauMs = it }),
        Param("aud_itd_cells", "Auditory pathway", "Aud Itd Cells",
            "AetherCortex --aud-itd-cells (default 15)",
            0.0f, 150.0f, true, { audItdCells.toFloat() }, { audItdCells = it.toInt() }),
        Param("aud_itd_range_us", "Auditory pathway", "Aud Itd Range Us",
            "AetherCortex --aud-itd-range-us (default 700.0)",
            0.0f, 7000.0f, false, { audItdRangeUs }, { audItdRangeUs = it }),
        Param("aud_mso_max_cf", "Auditory pathway", "Aud Mso Max Cf",
            "AetherCortex --aud-mso-max-cf (default 1500.0)",
            0.0f, 15000.0f, false, { audMsoMaxCf }, { audMsoMaxCf = it }),
        Param("aud_mso_ref", "Auditory pathway", "Aud Mso Ref",
            "AetherCortex --aud-mso-ref (default 10000.0)",
            0.0f, 100000.0f, false, { audMsoRef }, { audMsoRef = it }),
        Param("aud_mso_tau_ms", "Auditory pathway", "Aud Mso Tau Ms",
            "AetherCortex --aud-mso-tau-ms (default 5.0)",
            0.0f, 50.0f, false, { audMsoTauMs }, { audMsoTauMs = it }),
        Param("aud_lso_inh", "Auditory pathway", "Aud Lso Inh",
            "AetherCortex --aud-lso-inh (default 1.0)",
            0.0f, 10.0f, false, { audLsoInh }, { audLsoInh = it }),
        Param("aud_ild_cells", "Auditory pathway", "Aud Ild Cells",
            "AetherCortex --aud-ild-cells (default 7)",
            0.0f, 70.0f, true, { audIldCells.toFloat() }, { audIldCells = it.toInt() }),
        Param("aud_ild_width", "Auditory pathway", "Aud Ild Width",
            "AetherCortex --aud-ild-width (default 0.25)",
            0.0f, 2.5f, false, { audIldWidth }, { audIldWidth = it }),
        Param("aud_azimuths", "Auditory pathway", "Aud Azimuths",
            "AetherCortex --aud-azimuths (default 19)",
            0.0f, 190.0f, true, { audAzimuths.toFloat() }, { audAzimuths = it.toInt() }),
        Param("aud_space_w_init", "Auditory pathway", "Aud Space W Init",
            "AetherCortex --aud-space-w-init (default 0.01)",
            0.0f, 1.0f, false, { audSpaceWInit }, { audSpaceWInit = it }),
        Param("aud_space_learning_rate", "Auditory pathway", "Aud Space Learning Rate",
            "AetherCortex --aud-space-learning-rate (default 0.2)",
            0.0f, 2.0f, false, { audSpaceLearningRate }, { audSpaceLearningRate = it }),
        Param("aud_space_teach_deg", "Auditory pathway", "Aud Space Teach Deg",
            "AetherCortex --aud-space-teach-deg (default 10.0)",
            0.0f, 100.0f, false, { audSpaceTeachDeg }, { audSpaceTeachDeg = it }),
        Param("aud_level_lo", "Auditory pathway", "Aud Level Lo",
            "AetherCortex --aud-level-lo (default 20.0)",
            0.0f, 200.0f, false, { audLevelLo }, { audLevelLo = it }),
        Param("aud_level_hi", "Auditory pathway", "Aud Level Hi",
            "AetherCortex --aud-level-hi (default 150.0)",
            0.0f, 1500.0f, false, { audLevelHi }, { audLevelHi = it }),
        Param("aud_space_wta", "Auditory pathway", "Aud Space Wta",
            "AetherCortex --aud-space-wta (default 0.98)",
            0.0f, 9.8f, false, { audSpaceWta }, { audSpaceWta = it }),
        Param("aud_head_radius_m", "Auditory pathway", "Aud Head Radius M",
            "AetherCortex --aud-head-radius-m (default 0.0875)",
            0.0f, 1.0f, false, { audHeadRadiusM }, { audHeadRadiusM = it }),
        Param("aud_sound_speed", "Auditory pathway", "Aud Sound Speed",
            "AetherCortex --aud-sound-speed (default 343.0)",
            0.0f, 3430.0f, false, { audSoundSpeed }, { audSoundSpeed = it }),
        Param("ac_core_per_channel", "Auditory pathway", "Ac Core Per Channel",
            "AetherCortex --ac-core-per-channel (default 5)",
            0.0f, 50.0f, true, { acCorePerChannel.toFloat() }, { acCorePerChannel = it.toInt() }),
        Param("ac_core_sigma", "Auditory pathway", "Ac Core Sigma",
            "AetherCortex --ac-core-sigma (default 0.6)",
            0.0f, 6.0f, false, { acCoreSigma }, { acCoreSigma = it }),
        Param("ac_sideband_sigma", "Auditory pathway", "Ac Sideband Sigma",
            "AetherCortex --ac-sideband-sigma (default 2.0)",
            0.0f, 20.0f, false, { acSidebandSigma }, { acSidebandSigma = it }),
        Param("ac_w_in", "Auditory pathway", "Ac W In",
            "AetherCortex --ac-w-in (default 250.0)",
            0.0f, 2500.0f, false, { acWIn }, { acWIn = it }),
        Param("ac_w_sideband", "Auditory pathway", "Ac W Sideband",
            "AetherCortex --ac-w-sideband (default 30.0)",
            0.0f, 300.0f, false, { acWSideband }, { acWSideband = it }),
        Param("ac_w_core_side", "Auditory pathway", "Ac W Core Side",
            "AetherCortex --ac-w-core-side (default 15.0)",
            0.0f, 150.0f, false, { acWCoreSide }, { acWCoreSide = it }),
        Param("ac_tonic", "Auditory pathway", "Ac Tonic",
            "AetherCortex --ac-tonic (default 0.0)",
            0.0f, 1.0f, false, { acTonic }, { acTonic = it }),
        Param("ac_tau_exc_ms", "Auditory pathway", "Ac Tau Exc Ms",
            "AetherCortex --ac-tau-exc-ms (default 10.0)",
            0.0f, 100.0f, false, { acTauExcMs }, { acTauExcMs = it }),
        Param("ac_belt_sites", "Auditory pathway", "Ac Belt Sites",
            "AetherCortex --ac-belt-sites (default 16)",
            0.0f, 160.0f, true, { acBeltSites.toFloat() }, { acBeltSites = it.toInt() }),
        Param("ac_belt_span", "Auditory pathway", "Ac Belt Span",
            "AetherCortex --ac-belt-span (default 5)",
            0.0f, 50.0f, true, { acBeltSpan.toFloat() }, { acBeltSpan = it.toInt() }),
        Param("ac_fm_step", "Auditory pathway", "Ac Fm Step",
            "AetherCortex --ac-fm-step (default 2)",
            0.0f, 20.0f, true, { acFmStep.toFloat() }, { acFmStep = it.toInt() }),
        Param("ac_fm_delay_ms", "Auditory pathway", "Ac Fm Delay Ms",
            "AetherCortex --ac-fm-delay-ms (default 30.0)",
            0.0f, 300.0f, false, { acFmDelayMs }, { acFmDelayMs = it }),
        Param("ac_w_belt_band", "Auditory pathway", "Ac W Belt Band",
            "AetherCortex --ac-w-belt-band (default 30.0)",
            0.0f, 300.0f, false, { acWBeltBand }, { acWBeltBand = it }),
        Param("ac_w_belt_fm", "Auditory pathway", "Ac W Belt Fm",
            "AetherCortex --ac-w-belt-fm (default 500.0)",
            0.0f, 5000.0f, false, { acWBeltFm }, { acWBeltFm = it }),
        Param("ac_belt_tonic", "Auditory pathway", "Ac Belt Tonic",
            "AetherCortex --ac-belt-tonic (default 0.0)",
            0.0f, 1.0f, false, { acBeltTonic }, { acBeltTonic = it }),
        Param("ac_parabelt", "Auditory pathway", "Ac Parabelt",
            "AetherCortex --ac-parabelt (default 32)",
            0.0f, 320.0f, true, { acParabelt.toFloat() }, { acParabelt = it.toInt() }),
        Param("ac_w_pb", "Auditory pathway", "Ac W Pb",
            "AetherCortex --ac-w-pb (default 1000.0)",
            0.0f, 10000.0f, false, { acWPb }, { acWPb = it }),
        Param("ac_w_pb_inh", "Auditory pathway", "Ac W Pb Inh",
            "AetherCortex --ac-w-pb-inh (default 100.0)",
            0.0f, 1000.0f, false, { acWPbInh }, { acWPbInh = it }),
        Param("ac_w_pb_e_i", "Auditory pathway", "Ac W Pb E I",
            "AetherCortex --ac-w-pb-e-i (default 2.0)",
            0.0f, 20.0f, false, { acWPbEI }, { acWPbEI = it }),
        Param("ac_tau_pb_ms", "Auditory pathway", "Ac Tau Pb Ms",
            "AetherCortex --ac-tau-pb-ms (default 20.0)",
            0.0f, 200.0f, false, { acTauPbMs }, { acTauPbMs = it }),
        Param("ac_pb_inh_cells", "Auditory pathway", "Ac Pb Inh Cells",
            "AetherCortex --ac-pb-inh-cells (default 10)",
            0.0f, 100.0f, true, { acPbInhCells.toFloat() }, { acPbInhCells = it.toInt() }),
        Param("ac_pb_learning_rate", "Auditory pathway", "Ac Pb Learning Rate",
            "AetherCortex --ac-pb-learning-rate (default 0.2)",
            0.0f, 2.0f, false, { acPbLearningRate }, { acPbLearningRate = it }),
        Param("ac_pb_winners", "Auditory pathway", "Ac Pb Winners",
            "AetherCortex --ac-pb-winners (default 2)",
            0.0f, 20.0f, true, { acPbWinners.toFloat() }, { acPbWinners = it.toInt() }),
        Param("sts_per_category", "Audiovisual speech and touch", "Sts Per Category",
            "AetherCortex --sts-per-category (default 20)",
            0.0f, 200.0f, true, { stsPerCategory.toFloat() }, { stsPerCategory = it.toInt() }),
        Param("sts_inh_cells", "Audiovisual speech and touch", "Sts Inh Cells",
            "AetherCortex --sts-inh-cells (default 10)",
            0.0f, 100.0f, true, { stsInhCells.toFloat() }, { stsInhCells = it.toInt() }),
        Param("sts_trace_ms", "Audiovisual speech and touch", "Sts Trace Ms",
            "AetherCortex --sts-trace-ms (default 50.0)",
            0.0f, 500.0f, false, { stsTraceMs }, { stsTraceMs = it }),
        Param("sts_width_a", "Audiovisual speech and touch", "Sts Width A",
            "AetherCortex --sts-width-a (default 0.5)",
            0.0f, 5.0f, false, { stsWidthA }, { stsWidthA = it }),
        Param("sts_width_v", "Audiovisual speech and touch", "Sts Width V",
            "AetherCortex --sts-width-v (default 0.4)",
            0.0f, 4.0f, false, { stsWidthV }, { stsWidthV = it }),
        Param("sts_w_a", "Audiovisual speech and touch", "Sts W A",
            "AetherCortex --sts-w-a (default 150.0)",
            0.0f, 1500.0f, false, { stsWA }, { stsWA = it }),
        Param("sts_w_v", "Audiovisual speech and touch", "Sts W V",
            "AetherCortex --sts-w-v (default 120.0)",
            0.0f, 1200.0f, false, { stsWV }, { stsWV = it }),
        Param("sts_w_av", "Audiovisual speech and touch", "Sts W Av",
            "AetherCortex --sts-w-av (default 600.0)",
            0.0f, 6000.0f, false, { stsWAv }, { stsWAv = it }),
        Param("sts_w_inh", "Audiovisual speech and touch", "Sts W Inh",
            "AetherCortex --sts-w-inh (default 200.0)",
            0.0f, 2000.0f, false, { stsWInh }, { stsWInh = it }),
        Param("sts_w_e_i", "Audiovisual speech and touch", "Sts W E I",
            "AetherCortex --sts-w-e-i (default 20.0)",
            0.0f, 200.0f, false, { stsWEI }, { stsWEI = it }),
        Param("sts_tonic", "Audiovisual speech and touch", "Sts Tonic",
            "AetherCortex --sts-tonic (default 0.0)",
            0.0f, 1.0f, false, { stsTonic }, { stsTonic = it }),
        Param("sts_learning_rate", "Audiovisual speech and touch", "Sts Learning Rate",
            "AetherCortex --sts-learning-rate (default 0.2)",
            0.0f, 2.0f, false, { stsLearningRate }, { stsLearningRate = it }),
        Param("sts_phoneme_gain", "Audiovisual speech and touch", "Sts Phoneme Gain",
            "AetherCortex --sts-phoneme-gain (default 1.0)",
            0.0f, 10.0f, false, { stsPhonemeGain }, { stsPhonemeGain = it }),
        Param("soma_rf_spacing", "Audiovisual speech and touch", "Soma Rf Spacing",
            "AetherCortex --soma-rf-spacing (default 1.5)",
            0.0f, 15.0f, false, { somaRfSpacing }, { somaRfSpacing = it }),
        Param("soma_pc_rf_cm", "Audiovisual speech and touch", "Soma Pc Rf Cm",
            "AetherCortex --soma-pc-rf-cm (default 2.0)",
            0.0f, 20.0f, false, { somaPcRfCm }, { somaPcRfCm = it }),
        Param("soma_ramp_ms", "Audiovisual speech and touch", "Soma Ramp Ms",
            "AetherCortex --soma-ramp-ms (default 10.0)",
            0.0f, 100.0f, false, { somaRampMs }, { somaRampMs = it }),
        Param("soma_muscle_stretch", "Audiovisual speech and touch", "Soma Muscle Stretch",
            "AetherCortex --soma-muscle-stretch (default 1.0)",
            0.0f, 10.0f, false, { somaMuscleStretch }, { somaMuscleStretch = it }),
        Param("soma_sa_gain", "Audiovisual speech and touch", "Soma Sa Gain",
            "AetherCortex --soma-sa-gain (default 150.0)",
            0.0f, 1500.0f, false, { somaSaGain }, { somaSaGain = it }),
        Param("soma_sa_dyn", "Audiovisual speech and touch", "Soma Sa Dyn",
            "AetherCortex --soma-sa-dyn (default 2.0)",
            0.0f, 20.0f, false, { somaSaDyn }, { somaSaDyn = it }),
        Param("soma_ra_gain", "Audiovisual speech and touch", "Soma Ra Gain",
            "AetherCortex --soma-ra-gain (default 4.0)",
            0.0f, 40.0f, false, { somaRaGain }, { somaRaGain = it }),
        Param("soma_pc_gain", "Audiovisual speech and touch", "Soma Pc Gain",
            "AetherCortex --soma-pc-gain (default 0.02)",
            0.0f, 1.0f, false, { somaPcGain }, { somaPcGain = it }),
        Param("soma_pc_max", "Audiovisual speech and touch", "Soma Pc Max",
            "AetherCortex --soma-pc-max (default 300.0)",
            0.0f, 3000.0f, false, { somaPcMax }, { somaPcMax = it }),
        Param("soma_ia_base", "Audiovisual speech and touch", "Soma Ia Base",
            "AetherCortex --soma-ia-base (default 40.0)",
            0.0f, 400.0f, false, { somaIaBase }, { somaIaBase = it }),
        Param("soma_ia_len", "Audiovisual speech and touch", "Soma Ia Len",
            "AetherCortex --soma-ia-len (default 60.0)",
            0.0f, 600.0f, false, { somaIaLen }, { somaIaLen = it }),
        Param("soma_ia_vel", "Audiovisual speech and touch", "Soma Ia Vel",
            "AetherCortex --soma-ia-vel (default 20.0)",
            0.0f, 200.0f, false, { somaIaVel }, { somaIaVel = it }),
        Param("soma_ii_base", "Audiovisual speech and touch", "Soma Ii Base",
            "AetherCortex --soma-ii-base (default 40.0)",
            0.0f, 400.0f, false, { somaIiBase }, { somaIiBase = it }),
        Param("soma_ii_len", "Audiovisual speech and touch", "Soma Ii Len",
            "AetherCortex --soma-ii-len (default 60.0)",
            0.0f, 600.0f, false, { somaIiLen }, { somaIiLen = it }),
        Param("soma_ib_gain", "Audiovisual speech and touch", "Soma Ib Gain",
            "AetherCortex --soma-ib-gain (default 100.0)",
            0.0f, 1000.0f, false, { somaIbGain }, { somaIbGain = it }),
        Param("soma_tonic", "Audiovisual speech and touch", "Soma Tonic",
            "AetherCortex --soma-tonic (default 0.0)",
            0.0f, 1.0f, false, { somaTonic }, { somaTonic = it }),
        Param("soma_dcn_surround", "Audiovisual speech and touch", "Soma Dcn Surround",
            "AetherCortex --soma-dcn-surround (default 2.0)",
            0.0f, 20.0f, false, { somaDcnSurround }, { somaDcnSurround = it }),
        Param("soma_w_dcn", "Audiovisual speech and touch", "Soma W Dcn",
            "AetherCortex --soma-w-dcn (default 250.0)",
            0.0f, 2500.0f, false, { somaWDcn }, { somaWDcn = it }),
        Param("soma_w_dcn_sur", "Audiovisual speech and touch", "Soma W Dcn Sur",
            "AetherCortex --soma-w-dcn-sur (default 20.0)",
            0.0f, 200.0f, false, { somaWDcnSur }, { somaWDcnSur = it }),
        Param("soma_3b_pool", "Audiovisual speech and touch", "Soma 3B Pool",
            "AetherCortex --soma-3b-pool (default 1.0)",
            0.0f, 10.0f, false, { soma3BPool }, { soma3BPool = it }),
        Param("soma_3b_surround", "Audiovisual speech and touch", "Soma 3B Surround",
            "AetherCortex --soma-3b-surround (default 3.0)",
            0.0f, 30.0f, false, { soma3BSurround }, { soma3BSurround = it }),
        Param("soma_w_3b", "Audiovisual speech and touch", "Soma W 3B",
            "AetherCortex --soma-w-3b (default 1000.0)",
            0.0f, 10000.0f, false, { somaW3B }, { somaW3B = it }),
        Param("soma_w_3b_sur", "Audiovisual speech and touch", "Soma W 3B Sur",
            "AetherCortex --soma-w-3b-sur (default 300.0)",
            0.0f, 3000.0f, false, { somaW3BSur }, { somaW3BSur = it }),
        Param("soma_area1_pool", "Audiovisual speech and touch", "Soma Area1 Pool",
            "AetherCortex --soma-area1-pool (default 3.0)",
            0.0f, 30.0f, false, { somaArea1Pool }, { somaArea1Pool = it }),
        Param("soma_w_1", "Audiovisual speech and touch", "Soma W 1",
            "AetherCortex --soma-w-1 (default 600.0)",
            0.0f, 6000.0f, false, { somaW1 }, { somaW1 = it }),
        Param("soma_w_1_ra", "Audiovisual speech and touch", "Soma W 1 Ra",
            "AetherCortex --soma-w-1-ra (default 300.0)",
            0.0f, 3000.0f, false, { somaW1Ra }, { somaW1Ra = it }),
        Param("soma_area2_pool", "Audiovisual speech and touch", "Soma Area2 Pool",
            "AetherCortex --soma-area2-pool (default 6.0)",
            0.0f, 60.0f, false, { somaArea2Pool }, { somaArea2Pool = it }),
        Param("soma_w_2", "Audiovisual speech and touch", "Soma W 2",
            "AetherCortex --soma-w-2 (default 800.0)",
            0.0f, 8000.0f, false, { somaW2 }, { somaW2 = it }),
        Param("soma_cortex_tonic", "Audiovisual speech and touch", "Soma Cortex Tonic",
            "AetherCortex --soma-cortex-tonic (default 0.0)",
            0.0f, 1.0f, false, { somaCortexTonic }, { somaCortexTonic = it }),
        Param("soma_3a_per_joint", "Audiovisual speech and touch", "Soma 3A Per Joint",
            "AetherCortex --soma-3a-per-joint (default 24)",
            0.0f, 240.0f, true, { soma3APerJoint.toFloat() }, { soma3APerJoint = it.toInt() }),
        Param("soma_3a_width", "Audiovisual speech and touch", "Soma 3A Width",
            "AetherCortex --soma-3a-width (default 15.0)",
            0.0f, 150.0f, false, { soma3AWidth }, { soma3AWidth = it }),
        Param("soma_ia_3a", "Audiovisual speech and touch", "Soma Ia 3A",
            "AetherCortex --soma-ia-3a (default 0.0)",
            0.0f, 1.0f, false, { somaIa3A }, { somaIa3A = it }),
        Param("soma_w_3a", "Audiovisual speech and touch", "Soma W 3A",
            "AetherCortex --soma-w-3a (default 150.0)",
            0.0f, 1500.0f, false, { somaW3A }, { somaW3A = it }),
        Param("soma_babble_epochs", "Audiovisual speech and touch", "Soma Babble Epochs",
            "AetherCortex --soma-babble-epochs (default 10)",
            0.0f, 100.0f, true, { somaBabbleEpochs.toFloat() }, { somaBabbleEpochs = it.toInt() }),
        Param("soma_3a_learning_rate", "Audiovisual speech and touch", "Soma 3A Learning Rate",
            "AetherCortex --soma-3a-learning-rate (default 0.1)",
            0.0f, 1.0f, false, { soma3ALearningRate }, { soma3ALearningRate = it }),
        Param("soma_som_width", "Audiovisual speech and touch", "Soma Som Width",
            "AetherCortex --soma-som-width (default 3.0)",
            0.0f, 30.0f, false, { somaSomWidth }, { somaSomWidth = it }),
        Param("soma_feel_ms", "Audiovisual speech and touch", "Soma Feel Ms",
            "AetherCortex --soma-feel-ms (default 100)",
            0.0f, 1000.0f, true, { somaFeelMs.toFloat() }, { somaFeelMs = it.toInt() }),
        Param("soma_salience_hz", "Audiovisual speech and touch", "Soma Salience Hz",
            "AetherCortex --soma-salience-hz (default 20.0)",
            0.0f, 200.0f, false, { somaSalienceHz }, { somaSalienceHz = it }),
        Param("soma_salience_gain", "Audiovisual speech and touch", "Soma Salience Gain",
            "AetherCortex --soma-salience-gain (default 0.5)",
            0.0f, 5.0f, false, { somaSalienceGain }, { somaSalienceGain = it }),
        Param("sensory_field_deg", "Speech planning and the streams", "Sensory Field Deg",
            "AetherCortex --sensory-field-deg (default 40.0)",
            0.0f, 400.0f, false, { sensoryFieldDeg }, { sensoryFieldDeg = it }),
        Param("lang_per_item", "Speech planning and the streams", "Lang Per Item",
            "AetherCortex --lang-per-item (default 4)",
            0.0f, 40.0f, true, { langPerItem.toFloat() }, { langPerItem = it.toInt() }),
        Param("lang_jitter_pa", "Speech planning and the streams", "Lang Jitter Pa",
            "AetherCortex --lang-jitter-pa (default 20.0)",
            0.0f, 200.0f, false, { langJitterPa }, { langJitterPa = it }),
        Param("lang_slot_ms", "Speech planning and the streams", "Lang Slot Ms",
            "AetherCortex --lang-slot-ms (default 100)",
            0.0f, 1000.0f, true, { langSlotMs.toFloat() }, { langSlotMs = it.toInt() }),
        Param("lang_slot_gap_ms", "Speech planning and the streams", "Lang Slot Gap Ms",
            "AetherCortex --lang-slot-gap-ms (default 20)",
            0.0f, 200.0f, true, { langSlotGapMs.toFloat() }, { langSlotGapMs = it.toInt() }),
        Param("lang_plan_pa", "Speech planning and the streams", "Lang Plan Pa",
            "AetherCortex --lang-plan-pa (default 200.0)",
            0.0f, 2000.0f, false, { langPlanPa }, { langPlanPa = it }),
        Param("lang_gradient", "Speech planning and the streams", "Lang Gradient",
            "AetherCortex --lang-gradient (default 0.92)",
            0.0f, 9.200000000000001f, false, { langGradient }, { langGradient = it }),
        Param("lang_noise_pa", "Speech planning and the streams", "Lang Noise Pa",
            "AetherCortex --lang-noise-pa (default 100.0)",
            0.0f, 1000.0f, false, { langNoisePa }, { langNoisePa = it }),
        Param("lang_noise_block_ms", "Speech planning and the streams", "Lang Noise Block Ms",
            "AetherCortex --lang-noise-block-ms (default 5)",
            0.0f, 50.0f, true, { langNoiseBlockMs.toFloat() }, { langNoiseBlockMs = it.toInt() }),
        Param("lang_deletion_pa", "Speech planning and the streams", "Lang Deletion Pa",
            "AetherCortex --lang-deletion-pa (default 300.0)",
            0.0f, 3000.0f, false, { langDeletionPa }, { langDeletionPa = it }),
        Param("lang_deletion_tau_ms", "Speech planning and the streams", "Lang Deletion Tau Ms",
            "AetherCortex --lang-deletion-tau-ms (default 900.0)",
            0.0f, 9000.0f, false, { langDeletionTauMs }, { langDeletionTauMs = it }),
        Param("lang_w_choice", "Speech planning and the streams", "Lang W Choice",
            "AetherCortex --lang-w-choice (default 250.0)",
            0.0f, 2500.0f, false, { langWChoice }, { langWChoice = it }),
        Param("lang_w_choice_inh", "Speech planning and the streams", "Lang W Choice Inh",
            "AetherCortex --lang-w-choice-inh (default 400.0)",
            0.0f, 4000.0f, false, { langWChoiceInh }, { langWChoiceInh = it }),
        Param("lang_w_inh_drive", "Speech planning and the streams", "Lang W Inh Drive",
            "AetherCortex --lang-w-inh-drive (default 300.0)",
            0.0f, 3000.0f, false, { langWInhDrive }, { langWInhDrive = it }),
        Param("lang_inh_cells", "Speech planning and the streams", "Lang Inh Cells",
            "AetherCortex --lang-inh-cells (default 10)",
            0.0f, 100.0f, true, { langInhCells.toFloat() }, { langInhCells = it.toInt() }),
        Param("lang_select_min", "Speech planning and the streams", "Lang Select Min",
            "AetherCortex --lang-select-min (default 6)",
            0.0f, 60.0f, true, { langSelectMin.toFloat() }, { langSelectMin = it.toInt() }),
        Param("lang_support_pa", "Speech planning and the streams", "Lang Support Pa",
            "AetherCortex --lang-support-pa (default 50.0)",
            0.0f, 500.0f, false, { langSupportPa }, { langSupportPa = it }),
        Param("lang_monitor_cells", "Speech planning and the streams", "Lang Monitor Cells",
            "AetherCortex --lang-monitor-cells (default 10)",
            0.0f, 100.0f, true, { langMonitorCells.toFloat() }, { langMonitorCells = it.toInt() }),
    )

    private fun params5(): List<Param> = listOf(
        Param("lang_w_monitor", "Speech planning and the streams", "Lang W Monitor",
            "AetherCortex --lang-w-monitor (default 92.0)",
            0.0f, 920.0f, false, { langWMonitor }, { langWMonitor = it }),
        Param("lang_monitor_noise_pa", "Speech planning and the streams", "Lang Monitor Noise Pa",
            "AetherCortex --lang-monitor-noise-pa (default 30.0)",
            0.0f, 300.0f, false, { langMonitorNoisePa }, { langMonitorNoisePa = it }),
        Param("lang_monitor_min", "Speech planning and the streams", "Lang Monitor Min",
            "AetherCortex --lang-monitor-min (default 15)",
            0.0f, 150.0f, true, { langMonitorMin.toFloat() }, { langMonitorMin = it.toInt() }),
        Param("lang_tau_exc_ms", "Speech planning and the streams", "Lang Tau Exc Ms",
            "AetherCortex --lang-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { langTauExcMs }, { langTauExcMs = it }),
        Param("lang_tau_inh_ms", "Speech planning and the streams", "Lang Tau Inh Ms",
            "AetherCortex --lang-tau-inh-ms (default 10.0)",
            0.0f, 100.0f, false, { langTauInhMs }, { langTauInhMs = it }),
        Param("lang_hear_ms", "Speech planning and the streams", "Lang Hear Ms",
            "AetherCortex --lang-hear-ms (default 80)",
            0.0f, 800.0f, true, { langHearMs.toFloat() }, { langHearMs = it.toInt() }),
        Param("lang_spt_per", "Speech planning and the streams", "Lang Spt Per",
            "AetherCortex --lang-spt-per (default 4)",
            0.0f, 40.0f, true, { langSptPer.toFloat() }, { langSptPer = it.toInt() }),
        Param("lang_w_spt", "Speech planning and the streams", "Lang W Spt",
            "AetherCortex --lang-w-spt (default 120.0)",
            0.0f, 1200.0f, false, { langWSpt }, { langWSpt = it }),
        Param("lang_spt_self", "Speech planning and the streams", "Lang Spt Self",
            "AetherCortex --lang-spt-self (default 180.0)",
            0.0f, 1800.0f, false, { langSptSelf }, { langSptSelf = it }),
        Param("lang_spt_half_hz", "Speech planning and the streams", "Lang Spt Half Hz",
            "AetherCortex --lang-spt-half-hz (default 5.0)",
            0.0f, 50.0f, false, { langSptHalfHz }, { langSptHalfHz = it }),
        Param("lang_spt_tau_ms", "Speech planning and the streams", "Lang Spt Tau Ms",
            "AetherCortex --lang-spt-tau-ms (default 100.0)",
            0.0f, 1000.0f, false, { langSptTauMs }, { langSptTauMs = it }),
        Param("lang_spt_depression", "Speech planning and the streams", "Lang Spt Depression",
            "AetherCortex --lang-spt-depression (default 1.0)",
            0.0f, 10.0f, false, { langSptDepression }, { langSptDepression = it }),
        Param("lang_spt_depression_ms", "Speech planning and the streams", "Lang Spt Depression Ms",
            "AetherCortex --lang-spt-depression-ms (default 2500.0)",
            0.0f, 25000.0f, false, { langSptDepressionMs }, { langSptDepressionMs = it }),
        Param("lang_spt_depression_hz", "Speech planning and the streams", "Lang Spt Depression Hz",
            "AetherCortex --lang-spt-depression-hz (default 10.0)",
            0.0f, 100.0f, false, { langSptDepressionHz }, { langSptDepressionHz = it }),
        Param("lang_spt_inh", "Speech planning and the streams", "Lang Spt Inh",
            "AetherCortex --lang-spt-inh (default 2.0)",
            0.0f, 20.0f, false, { langSptInh }, { langSptInh = it }),
        Param("lang_spt_ref_hz", "Speech planning and the streams", "Lang Spt Ref Hz",
            "AetherCortex --lang-spt-ref-hz (default 40.0)",
            0.0f, 400.0f, false, { langSptRefHz }, { langSptRefHz = it }),
        Param("lang_af_init", "Speech planning and the streams", "Lang Af Init",
            "AetherCortex --lang-af-init (default 0.3)",
            0.0f, 3.0f, false, { langAfInit }, { langAfInit = it }),
        Param("lang_af_learning_rate", "Speech planning and the streams", "Lang Af Learning Rate",
            "AetherCortex --lang-af-learning-rate (default 0.05)",
            0.0f, 1.0f, false, { langAfLearningRate }, { langAfLearningRate = it }),
        Param("lang_af_gain", "Speech planning and the streams", "Lang Af Gain",
            "AetherCortex --lang-af-gain (default 0.5)",
            0.0f, 5.0f, false, { langAfGain }, { langAfGain = it }),
        Param("lang_af_plan", "Speech planning and the streams", "Lang Af Plan",
            "AetherCortex --lang-af-plan (default 1.0)",
            0.0f, 10.0f, false, { langAfPlan }, { langAfPlan = it }),
        Param("lang_mtg_per", "Speech planning and the streams", "Lang Mtg Per",
            "AetherCortex --lang-mtg-per (default 4)",
            0.0f, 40.0f, true, { langMtgPer.toFloat() }, { langMtgPer = it.toInt() }),
        Param("lang_w_mtg", "Speech planning and the streams", "Lang W Mtg",
            "AetherCortex --lang-w-mtg (default 160.0)",
            0.0f, 1600.0f, false, { langWMtg }, { langWMtg = it }),
        Param("lang_mtg_gate_tau_ms", "Speech planning and the streams", "Lang Mtg Gate Tau Ms",
            "AetherCortex --lang-mtg-gate-tau-ms (default 120.0)",
            0.0f, 1200.0f, false, { langMtgGateTauMs }, { langMtgGateTauMs = it }),
        Param("lang_mtg_gate_ref", "Speech planning and the streams", "Lang Mtg Gate Ref",
            "AetherCortex --lang-mtg-gate-ref (default 0.3)",
            0.0f, 3.0f, false, { langMtgGateRef }, { langMtgGateRef = it }),
        Param("lang_mtg_hold", "Speech planning and the streams", "Lang Mtg Hold",
            "AetherCortex --lang-mtg-hold (default 40.0)",
            0.0f, 400.0f, false, { langMtgHold }, { langMtgHold = it }),
        Param("lang_mtg_inh", "Speech planning and the streams", "Lang Mtg Inh",
            "AetherCortex --lang-mtg-inh (default 10.0)",
            0.0f, 100.0f, false, { langMtgInh }, { langMtgInh = it }),
        Param("lang_mtg_ref_hz", "Speech planning and the streams", "Lang Mtg Ref Hz",
            "AetherCortex --lang-mtg-ref-hz (default 40.0)",
            0.0f, 400.0f, false, { langMtgRefHz }, { langMtgRefHz = it }),
        Param("lang_lex_plan", "Speech planning and the streams", "Lang Lex Plan",
            "AetherCortex --lang-lex-plan (default 0.5)",
            0.0f, 5.0f, false, { langLexPlan }, { langLexPlan = it }),
        Param("lang_lex_spt", "Speech planning and the streams", "Lang Lex Spt",
            "AetherCortex --lang-lex-spt (default 90.0)",
            0.0f, 900.0f, false, { langLexSpt }, { langLexSpt = it }),
        Param("lang_concept_ms", "Speech planning and the streams", "Lang Concept Ms",
            "AetherCortex --lang-concept-ms (default 150)",
            0.0f, 1500.0f, true, { langConceptMs.toFloat() }, { langConceptMs = it.toInt() }),
        Param("lang_name_pa", "Speech planning and the streams", "Lang Name Pa",
            "AetherCortex --lang-name-pa (default 140.0)",
            0.0f, 1400.0f, false, { langNamePa }, { langNamePa = it }),
        Param("atl_cells", "Speech planning and the streams", "Atl Cells",
            "AetherCortex --atl-cells (default 120)",
            0.0f, 1200.0f, true, { atlCells.toFloat() }, { atlCells = it.toInt() }),
        Param("atl_k", "Speech planning and the streams", "Atl K",
            "AetherCortex --atl-k (default 12)",
            0.0f, 120.0f, true, { atlK.toFloat() }, { atlK = it.toInt() }),
        Param("atl_w_in", "Speech planning and the streams", "Atl W In",
            "AetherCortex --atl-w-in (default 1000.0)",
            0.0f, 10000.0f, false, { atlWIn }, { atlWIn = it }),
        Param("atl_ffi", "Speech planning and the streams", "Atl Ffi",
            "AetherCortex --atl-ffi (default 1.0)",
            0.0f, 10.0f, false, { atlFfi }, { atlFfi = it }),
        Param("atl_w_inh", "Speech planning and the streams", "Atl W Inh",
            "AetherCortex --atl-w-inh (default 300.0)",
            0.0f, 3000.0f, false, { atlWInh }, { atlWInh = it }),
        Param("atl_inh_cells", "Speech planning and the streams", "Atl Inh Cells",
            "AetherCortex --atl-inh-cells (default 12)",
            0.0f, 120.0f, true, { atlInhCells.toFloat() }, { atlInhCells = it.toInt() }),
        Param("atl_w_inh_drive", "Speech planning and the streams", "Atl W Inh Drive",
            "AetherCortex --atl-w-inh-drive (default 200.0)",
            0.0f, 2000.0f, false, { atlWInhDrive }, { atlWInhDrive = it }),
        Param("atl_learning_rate", "Speech planning and the streams", "Atl Learning Rate",
            "AetherCortex --atl-learning-rate (default 0.05)",
            0.0f, 1.0f, false, { atlLearningRate }, { atlLearningRate = it }),
        Param("atl_homeostasis", "Speech planning and the streams", "Atl Homeostasis",
            "AetherCortex --atl-homeostasis (default 0.01)",
            0.0f, 1.0f, false, { atlHomeostasis }, { atlHomeostasis = it }),
        Param("atl_bias_max", "Speech planning and the streams", "Atl Bias Max",
            "AetherCortex --atl-bias-max (default 0.2)",
            0.0f, 2.0f, false, { atlBiasMax }, { atlBiasMax = it }),
        Param("atl_readout_rate", "Speech planning and the streams", "Atl Readout Rate",
            "AetherCortex --atl-readout-rate (default 0.2)",
            0.0f, 2.0f, false, { atlReadoutRate }, { atlReadoutRate = it }),
        Param("atl_epochs", "Speech planning and the streams", "Atl Epochs",
            "AetherCortex --atl-epochs (default 1000)",
            0.0f, 10000.0f, true, { atlEpochs.toFloat() }, { atlEpochs = it.toInt() }),
        Param("atl_ref_hz", "Speech planning and the streams", "Atl Ref Hz",
            "AetherCortex --atl-ref-hz (default 40.0)",
            0.0f, 400.0f, false, { atlRefHz }, { atlRefHz = it }),
        Param("atl_present_ms", "Speech planning and the streams", "Atl Present Ms",
            "AetherCortex --atl-present-ms (default 100)",
            0.0f, 1000.0f, true, { atlPresentMs.toFloat() }, { atlPresentMs = it.toInt() }),
        Param("atl_tonic", "Speech planning and the streams", "Atl Tonic",
            "AetherCortex --atl-tonic (default 0.0)",
            0.0f, 1.0f, false, { atlTonic }, { atlTonic = it }),
        Param("atl_concept_gain", "Speech planning and the streams", "Atl Concept Gain",
            "AetherCortex --atl-concept-gain (default 1.0)",
            0.0f, 10.0f, false, { atlConceptGain }, { atlConceptGain = it }),
        Param("atl_name_gain", "Speech planning and the streams", "Atl Name Gain",
            "AetherCortex --atl-name-gain (default 0.4)",
            0.0f, 4.0f, false, { atlNameGain }, { atlNameGain = it }),
        Param("diva_ssm_per", "Speech motor control", "Diva Ssm Per",
            "AetherCortex --diva-ssm-per (default 10)",
            0.0f, 100.0f, true, { divaSsmPer.toFloat() }, { divaSsmPer = it.toInt() }),
        Param("diva_ssm_pa", "Speech motor control", "Diva Ssm Pa",
            "AetherCortex --diva-ssm-pa (default 400.0)",
            0.0f, 4000.0f, false, { divaSsmPa }, { divaSsmPa = it }),
        Param("diva_m1_units", "Speech motor control", "Diva M1 Units",
            "AetherCortex --diva-m1-units (default 5)",
            0.0f, 50.0f, true, { divaM1Units.toFloat() }, { divaM1Units = it.toInt() }),
        Param("diva_ssm_ref_hz", "Speech motor control", "Diva Ssm Ref Hz",
            "AetherCortex --diva-ssm-ref-hz (default 40.0)",
            0.0f, 400.0f, false, { divaSsmRefHz }, { divaSsmRefHz = it }),
        Param("diva_recruit_pa", "Speech motor control", "Diva Recruit Pa",
            "AetherCortex --diva-recruit-pa (default 60.0)",
            0.0f, 600.0f, false, { divaRecruitPa }, { divaRecruitPa = it }),
        Param("diva_w_ff", "Speech motor control", "Diva W Ff",
            "AetherCortex --diva-w-ff (default 600.0)",
            0.0f, 6000.0f, false, { divaWFf }, { divaWFf = it }),
        Param("diva_m1_tonic", "Speech motor control", "Diva M1 Tonic",
            "AetherCortex --diva-m1-tonic (default 0.0)",
            0.0f, 1.0f, false, { divaM1Tonic }, { divaM1Tonic = it }),
        Param("diva_muscle_tau_ms", "Speech motor control", "Diva Muscle Tau Ms",
            "AetherCortex --diva-muscle-tau-ms (default 30.0)",
            0.0f, 300.0f, false, { divaMuscleTauMs }, { divaMuscleTauMs = it }),
        Param("diva_ref_hz", "Speech motor control", "Diva Ref Hz",
            "AetherCortex --diva-ref-hz (default 100.0)",
            0.0f, 1000.0f, false, { divaRefHz }, { divaRefHz = it }),
        Param("diva_aud_delay_ms", "Speech motor control", "Diva Aud Delay Ms",
            "AetherCortex --diva-aud-delay-ms (default 100)",
            0.0f, 1000.0f, true, { divaAudDelayMs.toFloat() }, { divaAudDelayMs = it.toInt() }),
        Param("diva_som_delay_ms", "Speech motor control", "Diva Som Delay Ms",
            "AetherCortex --diva-som-delay-ms (default 30)",
            0.0f, 300.0f, true, { divaSomDelayMs.toFloat() }, { divaSomDelayMs = it.toInt() }),
        Param("diva_err_per", "Speech motor control", "Diva Err Per",
            "AetherCortex --diva-err-per (default 4)",
            0.0f, 40.0f, true, { divaErrPer.toFloat() }, { divaErrPer = it.toInt() }),
        Param("diva_aud_spread", "Speech motor control", "Diva Aud Spread",
            "AetherCortex --diva-aud-spread (default 1.5)",
            0.0f, 15.0f, false, { divaAudSpread }, { divaAudSpread = it }),
        Param("diva_w_err", "Speech motor control", "Diva W Err",
            "AetherCortex --diva-w-err (default 600.0)",
            0.0f, 6000.0f, false, { divaWErr }, { divaWErr = it }),
        Param("diva_err_deadzone", "Speech motor control", "Diva Err Deadzone",
            "AetherCortex --diva-err-deadzone (default 0.04)",
            0.0f, 1.0f, false, { divaErrDeadzone }, { divaErrDeadzone = it }),
        Param("diva_region_max", "Speech motor control", "Diva Region Max",
            "AetherCortex --diva-region-max (default 0.5)",
            0.0f, 5.0f, false, { divaRegionMax }, { divaRegionMax = it }),
        Param("diva_success_error", "Speech motor control", "Diva Success Error",
            "AetherCortex --diva-success-error (default 0.1)",
            0.0f, 1.0f, false, { divaSuccessError }, { divaSuccessError = it }),
        Param("diva_err_tonic", "Speech motor control", "Diva Err Tonic",
            "AetherCortex --diva-err-tonic (default 0.0)",
            0.0f, 1.0f, false, { divaErrTonic }, { divaErrTonic = it }),
        Param("diva_err_ref_hz", "Speech motor control", "Diva Err Ref Hz",
            "AetherCortex --diva-err-ref-hz (default 100.0)",
            0.0f, 1000.0f, false, { divaErrRefHz }, { divaErrRefHz = it }),
        Param("diva_err_tau_ms", "Speech motor control", "Diva Err Tau Ms",
            "AetherCortex --diva-err-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { divaErrTauMs }, { divaErrTauMs = it }),
        Param("diva_g_aud", "Speech motor control", "Diva G Aud",
            "AetherCortex --diva-g-aud (default 0.6)",
            0.0f, 6.0f, false, { divaGAud }, { divaGAud = it }),
        Param("diva_g_som", "Speech motor control", "Diva G Som",
            "AetherCortex --diva-g-som (default 1.4)",
            0.0f, 14.0f, false, { divaGSom }, { divaGSom = it }),
        Param("diva_fb_pa", "Speech motor control", "Diva Fb Pa",
            "AetherCortex --diva-fb-pa (default 300.0)",
            0.0f, 3000.0f, false, { divaFbPa }, { divaFbPa = it }),
        Param("diva_ff_learning_rate", "Speech motor control", "Diva Ff Learning Rate",
            "AetherCortex --diva-ff-learning-rate (default 1.0)",
            0.0f, 10.0f, false, { divaFfLearningRate }, { divaFfLearningRate = it }),
        Param("diva_babble_rate", "Speech motor control", "Diva Babble Rate",
            "AetherCortex --diva-babble-rate (default 0.01)",
            0.0f, 1.0f, false, { divaBabbleRate }, { divaBabbleRate = it }),
        Param("diva_babble_trials", "Speech motor control", "Diva Babble Trials",
            "AetherCortex --diva-babble-trials (default 2000)",
            0.0f, 20000.0f, true, { divaBabbleTrials.toFloat() }, { divaBabbleTrials = it.toInt() }),
        Param("diva_target_rate", "Speech motor control", "Diva Target Rate",
            "AetherCortex --diva-target-rate (default 0.2)",
            0.0f, 2.0f, false, { divaTargetRate }, { divaTargetRate = it }),
        Param("diva_error_gain", "Speech motor control", "Diva Error Gain",
            "AetherCortex --diva-error-gain (default 1.0)",
            0.0f, 10.0f, false, { divaErrorGain }, { divaErrorGain = it }),
        Param("motor_act_ms", "Motor control", "Motor Act Ms",
            "AetherCortex --motor-act-ms (default 100)",
            0.0f, 1000.0f, true, { motorActMs.toFloat() }, { motorActMs = it.toInt() }),
        Param("mot_mn_per", "Motor control", "Mot Mn Per",
            "AetherCortex --mot-mn-per (default 12)",
            0.0f, 120.0f, true, { motMnPer.toFloat() }, { motMnPer = it.toInt() }),
        Param("mot_mn_recruit_pa", "Motor control", "Mot Mn Recruit Pa",
            "AetherCortex --mot-mn-recruit-pa (default 25.0)",
            0.0f, 250.0f, false, { motMnRecruitPa }, { motMnRecruitPa = it }),
        Param("mot_ia_per", "Motor control", "Mot Ia Per",
            "AetherCortex --mot-ia-per (default 4)",
            0.0f, 40.0f, true, { motIaPer.toFloat() }, { motIaPer = it.toInt() }),
        Param("mot_in_per", "Motor control", "Mot In Per",
            "AetherCortex --mot-in-per (default 4)",
            0.0f, 40.0f, true, { motInPer.toFloat() }, { motInPer = it.toInt() }),
        Param("mot_rc_per", "Motor control", "Mot Rc Per",
            "AetherCortex --mot-rc-per (default 4)",
            0.0f, 40.0f, true, { motRcPer.toFloat() }, { motRcPer = it.toInt() }),
        Param("mot_w_ia_mn", "Motor control", "Mot W Ia Mn",
            "AetherCortex --mot-w-ia-mn (default 150.0)",
            0.0f, 1500.0f, false, { motWIaMn }, { motWIaMn = it }),
        Param("mot_w_ia_in", "Motor control", "Mot W Ia In",
            "AetherCortex --mot-w-ia-in (default 100.0)",
            0.0f, 1000.0f, false, { motWIaIn }, { motWIaIn = it }),
        Param("mot_w_in_mn", "Motor control", "Mot W In Mn",
            "AetherCortex --mot-w-in-mn (default 120.0)",
            0.0f, 1200.0f, false, { motWInMn }, { motWInMn = it }),
        Param("mot_w_mn_rc", "Motor control", "Mot W Mn Rc",
            "AetherCortex --mot-w-mn-rc (default 40.0)",
            0.0f, 400.0f, false, { motWMnRc }, { motWMnRc = it }),
        Param("mot_w_rc_mn", "Motor control", "Mot W Rc Mn",
            "AetherCortex --mot-w-rc-mn (default 30.0)",
            0.0f, 300.0f, false, { motWRcMn }, { motWRcMn = it }),
        Param("mot_w_rc_in", "Motor control", "Mot W Rc In",
            "AetherCortex --mot-w-rc-in (default 30.0)",
            0.0f, 300.0f, false, { motWRcIn }, { motWRcIn = it }),
        Param("mot_w_ib", "Motor control", "Mot W Ib",
            "AetherCortex --mot-w-ib (default 40.0)",
            0.0f, 400.0f, false, { motWIb }, { motWIb = it }),
        Param("mot_ia_delay_ms", "Motor control", "Mot Ia Delay Ms",
            "AetherCortex --mot-ia-delay-ms (default 10)",
            0.0f, 100.0f, true, { motIaDelayMs.toFloat() }, { motIaDelayMs = it.toInt() }),
        Param("mot_eff_delay_ms", "Motor control", "Mot Eff Delay Ms",
            "AetherCortex --mot-eff-delay-ms (default 10)",
            0.0f, 100.0f, true, { motEffDelayMs.toFloat() }, { motEffDelayMs = it.toInt() }),
        Param("mot_cst_delay_ms", "Motor control", "Mot Cst Delay Ms",
            "AetherCortex --mot-cst-delay-ms (default 10)",
            0.0f, 100.0f, true, { motCstDelayMs.toFloat() }, { motCstDelayMs = it.toInt() }),
        Param("mot_w_cst", "Motor control", "Mot W Cst",
            "AetherCortex --mot-w-cst (default 1500.0)",
            0.0f, 15000.0f, false, { motWCst }, { motWCst = it }),
        Param("mot_w_cst_in", "Motor control", "Mot W Cst In",
            "AetherCortex --mot-w-cst-in (default 200.0)",
            0.0f, 2000.0f, false, { motWCstIn }, { motWCstIn = it }),
        Param("mot_mn_tonic", "Motor control", "Mot Mn Tonic",
            "AetherCortex --mot-mn-tonic (default 0.0)",
            0.0f, 1.0f, false, { motMnTonic }, { motMnTonic = it }),
        Param("mot_gamma", "Motor control", "Mot Gamma",
            "AetherCortex --mot-gamma (default 0.2)",
            0.0f, 2.0f, false, { motGamma }, { motGamma = it }),
        Param("mot_ia_gain", "Motor control", "Mot Ia Gain",
            "AetherCortex --mot-ia-gain (default 0.5)",
            0.0f, 5.0f, false, { motIaGain }, { motIaGain = it }),
        Param("mot_ref_hz", "Motor control", "Mot Ref Hz",
            "AetherCortex --mot-ref-hz (default 60.0)",
            0.0f, 600.0f, false, { motRefHz }, { motRefHz = it }),
        Param("mot_mn_tau_ms", "Motor control", "Mot Mn Tau Ms",
            "AetherCortex --mot-mn-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { motMnTauMs }, { motMnTauMs = it }),
        Param("mot_m1_tau_ms", "Motor control", "Mot M1 Tau Ms",
            "AetherCortex --mot-m1-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { motM1TauMs }, { motM1TauMs = it }),
        Param("mot_tau_act_ms", "Motor control", "Mot Tau Act Ms",
            "AetherCortex --mot-tau-act-ms (default 15.0)",
            0.0f, 150.0f, false, { motTauActMs }, { motTauActMs = it }),
        Param("mot_tau_deact_ms", "Motor control", "Mot Tau Deact Ms",
            "AetherCortex --mot-tau-deact-ms (default 40.0)",
            0.0f, 400.0f, false, { motTauDeactMs }, { motTauDeactMs = it }),
        Param("mot_plant_tau_ms", "Motor control", "Mot Plant Tau Ms",
            "AetherCortex --mot-plant-tau-ms (default 50.0)",
            0.0f, 500.0f, false, { motPlantTauMs }, { motPlantTauMs = it }),
        Param("mot_max_speed", "Motor control", "Mot Max Speed",
            "AetherCortex --mot-max-speed (default 10.0)",
            0.0f, 100.0f, false, { motMaxSpeed }, { motMaxSpeed = it }),
        Param("mot_stiff_tau_s", "Motor control", "Mot Stiff Tau S",
            "AetherCortex --mot-stiff-tau-s (default 2.0)",
            0.0f, 20.0f, false, { motStiffTauS }, { motStiffTauS = it }),
        Param("mot_cocontraction", "Motor control", "Mot Cocontraction",
            "AetherCortex --mot-cocontraction (default 0.25)",
            0.0f, 2.5f, false, { motCocontraction }, { motCocontraction = it }),
        Param("mot_proprio_delay_ms", "Motor control", "Mot Proprio Delay Ms",
            "AetherCortex --mot-proprio-delay-ms (default 20)",
            0.0f, 200.0f, true, { motProprioDelayMs.toFloat() }, { motProprioDelayMs = it.toInt() }),
        Param("mot_joint_per", "Motor control", "Mot Joint Per",
            "AetherCortex --mot-joint-per (default 4)",
            0.0f, 40.0f, true, { motJointPer.toFloat() }, { motJointPer = it.toInt() }),
        Param("mot_joint_pa", "Motor control", "Mot Joint Pa",
            "AetherCortex --mot-joint-pa (default 120.0)",
            0.0f, 1200.0f, false, { motJointPa }, { motJointPa = it }),
        Param("mot_m1_directions", "Motor control", "Mot M1 Directions",
            "AetherCortex --mot-m1-directions (default 8)",
            0.0f, 80.0f, true, { motM1Directions.toFloat() }, { motM1Directions = it.toInt() }),
        Param("mot_m1_postures", "Motor control", "Mot M1 Postures",
            "AetherCortex --mot-m1-postures (default 5)",
            0.0f, 50.0f, true, { motM1Postures.toFloat() }, { motM1Postures = it.toInt() }),
        Param("mot_m1_cells", "Motor control", "Mot M1 Cells",
            "AetherCortex --mot-m1-cells (default 200)",
            0.0f, 2000.0f, true, { motM1Cells.toFloat() }, { motM1Cells = it.toInt() }),
        Param("mot_m1_pa", "Motor control", "Mot M1 Pa",
            "AetherCortex --mot-m1-pa (default 150.0)",
            0.0f, 1500.0f, false, { motM1Pa }, { motM1Pa = it }),
        Param("mot_m1_base_pa", "Motor control", "Mot M1 Base Pa",
            "AetherCortex --mot-m1-base-pa (default 160.0)",
            0.0f, 1600.0f, false, { motM1BasePa }, { motM1BasePa = it }),
        Param("mot_m1_jitter_pa", "Motor control", "Mot M1 Jitter Pa",
            "AetherCortex --mot-m1-jitter-pa (default 30.0)",
            0.0f, 300.0f, false, { motM1JitterPa }, { motM1JitterPa = it }),
        Param("mot_m1_posture_width", "Motor control", "Mot M1 Posture Width",
            "AetherCortex --mot-m1-posture-width (default 0.9)",
            0.0f, 9.0f, false, { motM1PostureWidth }, { motM1PostureWidth = it }),
        Param("mot_m1_ref_hz", "Motor control", "Mot M1 Ref Hz",
            "AetherCortex --mot-m1-ref-hz (default 60.0)",
            0.0f, 600.0f, false, { motM1RefHz }, { motM1RefHz = it }),
        Param("mot_babble_trials", "Motor control", "Mot Babble Trials",
            "AetherCortex --mot-babble-trials (default 1000)",
            0.0f, 10000.0f, true, { motBabbleTrials.toFloat() }, { motBabbleTrials = it.toInt() }),
        Param("mot_babble_ms", "Motor control", "Mot Babble Ms",
            "AetherCortex --mot-babble-ms (default 300)",
            0.0f, 3000.0f, true, { motBabbleMs.toFloat() }, { motBabbleMs = it.toInt() }),
        Param("mot_babble_rate", "Motor control", "Mot Babble Rate",
            "AetherCortex --mot-babble-rate (default 0.05)",
            0.0f, 1.0f, false, { motBabbleRate }, { motBabbleRate = it }),
        Param("mot_babble_epochs", "Motor control", "Mot Babble Epochs",
            "AetherCortex --mot-babble-epochs (default 20)",
            0.0f, 200.0f, true, { motBabbleEpochs.toFloat() }, { motBabbleEpochs = it.toInt() }),
        Param("mot_babble_command", "Motor control", "Mot Babble Command",
            "AetherCortex --mot-babble-command (default 0.15)",
            0.0f, 1.5f, false, { motBabbleCommand }, { motBabbleCommand = it }),
        Param("mot_babble_margin_deg", "Motor control", "Mot Babble Margin Deg",
            "AetherCortex --mot-babble-margin-deg (default 3.0)",
            0.0f, 30.0f, false, { motBabbleMarginDeg }, { motBabbleMarginDeg = it }),
        Param("mot_go_max", "Motor control", "Mot Go Max",
            "AetherCortex --mot-go-max (default 8.0)",
            0.0f, 80.0f, false, { motGoMax }, { motGoMax = it }),
        Param("mot_go_tau_ms", "Motor control", "Mot Go Tau Ms",
            "AetherCortex --mot-go-tau-ms (default 150.0)",
            0.0f, 1500.0f, false, { motGoTauMs }, { motGoTauMs = it }),
        Param("mot_integrator_gain", "Motor control", "Mot Integrator Gain",
            "AetherCortex --mot-integrator-gain (default 3.0)",
            0.0f, 30.0f, false, { motIntegratorGain }, { motIntegratorGain = it }),
        Param("mot_integrator_max", "Motor control", "Mot Integrator Max",
            "AetherCortex --mot-integrator-max (default 0.5)",
            0.0f, 5.0f, false, { motIntegratorMax }, { motIntegratorMax = it }),
        Param("mot_integrator_range", "Motor control", "Mot Integrator Range",
            "AetherCortex --mot-integrator-range (default 0.2)",
            0.0f, 2.0f, false, { motIntegratorRange }, { motIntegratorRange = it }),
        Param("mot_go_hold", "Motor control", "Mot Go Hold",
            "AetherCortex --mot-go-hold (default 6.0)",
            0.0f, 60.0f, false, { motGoHold }, { motGoHold = it }),
        Param("mot_go_power", "Motor control", "Mot Go Power",
            "AetherCortex --mot-go-power (default 2.0)",
            0.0f, 20.0f, false, { motGoPower }, { motGoPower = it }),
        Param("mot_reach_ms", "Motor control", "Mot Reach Ms",
            "AetherCortex --mot-reach-ms (default 800)",
            0.0f, 8000.0f, true, { motReachMs.toFloat() }, { motReachMs = it.toInt() }),
        Param("mot_seq_gradient", "Motor control", "Mot Seq Gradient",
            "AetherCortex --mot-seq-gradient (default 0.8)",
            0.0f, 8.0f, false, { motSeqGradient }, { motSeqGradient = it }),
        Param("mot_seq_plan_pa", "Motor control", "Mot Seq Plan Pa",
            "AetherCortex --mot-seq-plan-pa (default 300.0)",
            0.0f, 3000.0f, false, { motSeqPlanPa }, { motSeqPlanPa = it }),
        Param("mot_seq_noise_pa", "Motor control", "Mot Seq Noise Pa",
            "AetherCortex --mot-seq-noise-pa (default 40.0)",
            0.0f, 400.0f, false, { motSeqNoisePa }, { motSeqNoisePa = it }),
        Param("ocu_ebn_cells", "Motor control", "Ocu Ebn Cells",
            "AetherCortex --ocu-ebn-cells (default 20)",
            0.0f, 200.0f, true, { ocuEbnCells.toFloat() }, { ocuEbnCells = it.toInt() }),
        Param("ocu_opn_cells", "Motor control", "Ocu Opn Cells",
            "AetherCortex --ocu-opn-cells (default 10)",
            0.0f, 100.0f, true, { ocuOpnCells.toFloat() }, { ocuOpnCells = it.toInt() }),
        Param("ocu_ebn_pa", "Motor control", "Ocu Ebn Pa",
            "AetherCortex --ocu-ebn-pa (default 3000.0)",
            0.0f, 30000.0f, false, { ocuEbnPa }, { ocuEbnPa = it }),
        Param("ocu_ebn_err_deg", "Motor control", "Ocu Ebn Err Deg",
            "AetherCortex --ocu-ebn-err-deg (default 20.0)",
            0.0f, 200.0f, false, { ocuEbnErrDeg }, { ocuEbnErrDeg = it }),
        Param("ocu_jitter_pa", "Motor control", "Ocu Jitter Pa",
            "AetherCortex --ocu-jitter-pa (default 20.0)",
            0.0f, 200.0f, false, { ocuJitterPa }, { ocuJitterPa = it }),
        Param("ocu_opn_tonic_pa", "Motor control", "Ocu Opn Tonic Pa",
            "AetherCortex --ocu-opn-tonic-pa (default 300.0)",
            0.0f, 3000.0f, false, { ocuOpnTonicPa }, { ocuOpnTonicPa = it }),
        Param("ocu_opn_pa", "Motor control", "Ocu Opn Pa",
            "AetherCortex --ocu-opn-pa (default 4000.0)",
            0.0f, 40000.0f, false, { ocuOpnPa }, { ocuOpnPa = it }),
        Param("ocu_trigger_ms", "Motor control", "Ocu Trigger Ms",
            "AetherCortex --ocu-trigger-ms (default 10.0)",
            0.0f, 100.0f, false, { ocuTriggerMs }, { ocuTriggerMs = it }),
        Param("ocu_latch_hz", "Motor control", "Ocu Latch Hz",
            "AetherCortex --ocu-latch-hz (default 50.0)",
            0.0f, 500.0f, false, { ocuLatchHz }, { ocuLatchHz = it }),
        Param("ocu_stop_deg", "Motor control", "Ocu Stop Deg",
            "AetherCortex --ocu-stop-deg (default 0.5)",
            0.0f, 5.0f, false, { ocuStopDeg }, { ocuStopDeg = it }),
        Param("ocu_vel_per_hz", "Motor control", "Ocu Vel Per Hz",
            "AetherCortex --ocu-vel-per-hz (default 1.4)",
            0.0f, 14.0f, false, { ocuVelPerHz }, { ocuVelPerHz = it }),
        Param("ocu_plant_tau_ms", "Motor control", "Ocu Plant Tau Ms",
            "AetherCortex --ocu-plant-tau-ms (default 150.0)",
            0.0f, 1500.0f, false, { ocuPlantTauMs }, { ocuPlantTauMs = it }),
        Param("ocu_ebn_tau_ms", "Motor control", "Ocu Ebn Tau Ms",
            "AetherCortex --ocu-ebn-tau-ms (default 5.0)",
            0.0f, 50.0f, false, { ocuEbnTauMs }, { ocuEbnTauMs = it }),
        Param("ocu_head_free_deg", "Motor control", "Ocu Head Free Deg",
            "AetherCortex --ocu-head-free-deg (default 15.0)",
            0.0f, 150.0f, false, { ocuHeadFreeDeg }, { ocuHeadFreeDeg = it }),
        Param("ocu_head_share", "Motor control", "Ocu Head Share",
            "AetherCortex --ocu-head-share (default 0.6)",
            0.0f, 6.0f, false, { ocuHeadShare }, { ocuHeadShare = it }),
        Param("ocu_range_deg", "Motor control", "Ocu Range Deg",
            "AetherCortex --ocu-range-deg (default 45.0)",
            0.0f, 450.0f, false, { ocuRangeDeg }, { ocuRangeDeg = it }),
        Param("face_mn_per", "Motor control", "Face Mn Per",
            "AetherCortex --face-mn-per (default 6)",
            0.0f, 60.0f, true, { faceMnPer.toFloat() }, { faceMnPer = it.toInt() }),
        Param("face_w_m1", "Motor control", "Face W M1",
            "AetherCortex --face-w-m1 (default 300.0)",
            0.0f, 3000.0f, false, { faceWM1 }, { faceWM1 = it }),
        Param("face_w_cma", "Motor control", "Face W Cma",
            "AetherCortex --face-w-cma (default 300.0)",
            0.0f, 3000.0f, false, { faceWCma }, { faceWCma = it }),
        Param("face_upper_ipsi", "Motor control", "Face Upper Ipsi",
            "AetherCortex --face-upper-ipsi (default 1.0)",
            0.0f, 10.0f, false, { faceUpperIpsi }, { faceUpperIpsi = it }),
        Param("face_lower_ipsi", "Motor control", "Face Lower Ipsi",
            "AetherCortex --face-lower-ipsi (default 0.1)",
            0.0f, 1.0f, false, { faceLowerIpsi }, { faceLowerIpsi = it }),
        Param("face_ref_hz", "Motor control", "Face Ref Hz",
            "AetherCortex --face-ref-hz (default 60.0)",
            0.0f, 600.0f, false, { faceRefHz }, { faceRefHz = it }),
        Param("face_tau_ms", "Motor control", "Face Tau Ms",
            "AetherCortex --face-tau-ms (default 40.0)",
            0.0f, 400.0f, false, { faceTauMs }, { faceTauMs = it }),
        Param("nuc_cells", "Neuromodulatory nuclei", "Nuc Cells",
            "AetherCortex --nuc-cells (default 24)",
            0.0f, 240.0f, true, { nucCells.toFloat() }, { nucCells = it.toInt() }),
        Param("nuc_jitter_pa", "Neuromodulatory nuclei", "Nuc Jitter Pa",
            "AetherCortex --nuc-jitter-pa (default 12.0)",
            0.0f, 120.0f, false, { nucJitterPa }, { nucJitterPa = it }),
        Param("nuc_tau_exc_ms", "Neuromodulatory nuclei", "Nuc Tau Exc Ms",
            "AetherCortex --nuc-tau-exc-ms (default 5.0)",
            0.0f, 50.0f, false, { nucTauExcMs }, { nucTauExcMs = it }),
        Param("nuc_tau_inh_ms", "Neuromodulatory nuclei", "Nuc Tau Inh Ms",
            "AetherCortex --nuc-tau-inh-ms (default 10.0)",
            0.0f, 100.0f, false, { nucTauInhMs }, { nucTauInhMs = it }),
        Param("nuc_phasic_ms", "Neuromodulatory nuclei", "Nuc Phasic Ms",
            "AetherCortex --nuc-phasic-ms (default 150)",
            0.0f, 1500.0f, true, { nucPhasicMs.toFloat() }, { nucPhasicMs = it.toInt() }),
        Param("nuc_interpass_s", "Neuromodulatory nuclei", "Nuc Interpass S",
            "AetherCortex --nuc-interpass-s (default 1.0)",
            0.0f, 10.0f, false, { nucInterpassS }, { nucInterpassS = it }),
        Param("nuc_seed", "Neuromodulatory nuclei", "Nuc Seed",
            "AetherCortex --nuc-seed (default 31)",
            0.0f, 310.0f, true, { nucSeed.toFloat() }, { nucSeed = it.toInt() }),
        Param("nuc_gaba_ms", "Neuromodulatory nuclei", "Nuc Gaba Ms",
            "AetherCortex --nuc-gaba-ms (default 50.0)",
            0.0f, 500.0f, false, { nucGabaMs }, { nucGabaMs = it }),
        Param("nuc_sleep_h", "Neuromodulatory nuclei", "Nuc Sleep H",
            "AetherCortex --nuc-sleep-h (default 8.0)",
            0.0f, 80.0f, false, { nucSleepH }, { nucSleepH = it }),
        Param("nuc_window_ms", "Neuromodulatory nuclei", "Nuc Window Ms",
            "AetherCortex --nuc-window-ms (default 2000)",
            0.0f, 20000.0f, true, { nucWindowMs.toFloat() }, { nucWindowMs = it.toInt() }),
        Param("nuc_arousal_noise", "Neuromodulatory nuclei", "Nuc Arousal Noise",
            "AetherCortex --nuc-arousal-noise (default 0.3)",
            0.0f, 3.0f, false, { nucArousalNoise }, { nucArousalNoise = it }),
        Param("lc_bias_pa", "Neuromodulatory nuclei", "Lc Bias Pa",
            "AetherCortex --lc-bias-pa (default 102.0)",
            0.0f, 1020.0f, false, { lcBiasPa }, { lcBiasPa = it }),
        Param("lc_utility_pa", "Neuromodulatory nuclei", "Lc Utility Pa",
            "AetherCortex --lc-utility-pa (default 60.0)",
            0.0f, 600.0f, false, { lcUtilityPa }, { lcUtilityPa = it }),
        Param("lc_phasic_pa", "Neuromodulatory nuclei", "Lc Phasic Pa",
            "AetherCortex --lc-phasic-pa (default 140.0)",
            0.0f, 1400.0f, false, { lcPhasicPa }, { lcPhasicPa = it }),
        Param("lc_orx_pa", "Neuromodulatory nuclei", "Lc Orx Pa",
            "AetherCortex --lc-orx-pa (default 25.0)",
            0.0f, 250.0f, false, { lcOrxPa }, { lcOrxPa = it }),
        Param("lc_crf_pa", "Neuromodulatory nuclei", "Lc Crf Pa",
            "AetherCortex --lc-crf-pa (default 40.0)",
            0.0f, 400.0f, false, { lcCrfPa }, { lcCrfPa = it }),
        Param("lc_a2_pa", "Neuromodulatory nuclei", "Lc A2 Pa",
            "AetherCortex --lc-a2-pa (default 70.0)",
            0.0f, 700.0f, false, { lcA2Pa }, { lcA2Pa = it }),
        Param("lc_a2_pre", "Neuromodulatory nuclei", "Lc A2 Pre",
            "AetherCortex --lc-a2-pre (default 0.7)",
            0.0f, 7.0f, false, { lcA2Pre }, { lcA2Pre = it }),
        Param("kd_a2_pre", "Neuromodulatory nuclei", "Kd A2 Pre",
            "AetherCortex --kd-a2-pre (default 1.0)",
            0.0f, 10.0f, false, { kdA2Pre }, { kdA2Pre = it }),
        Param("kd_a2_auto", "Neuromodulatory nuclei", "Kd A2 Auto",
            "AetherCortex --kd-a2-auto (default 0.3)",
            0.0f, 3.0f, false, { kdA2Auto }, { kdA2Auto = it }),
        Param("lc_vlpo_pa", "Neuromodulatory nuclei", "Lc Vlpo Pa",
            "AetherCortex --lc-vlpo-pa (default 40.0)",
            0.0f, 400.0f, false, { lcVlpoPa }, { lcVlpoPa = it }),
        Param("lc_ref_hz", "Neuromodulatory nuclei", "Lc Ref Hz",
            "AetherCortex --lc-ref-hz (default 4.0)",
            0.0f, 40.0f, false, { lcRefHz }, { lcRefHz = it }),
        Param("ne_uptake_ms", "Neuromodulatory nuclei", "Ne Uptake Ms",
            "AetherCortex --ne-uptake-ms (default 300.0)",
            0.0f, 3000.0f, false, { neUptakeMs }, { neUptakeMs = it }),
        Param("ne_tonic_tau_s", "Neuromodulatory nuclei", "Ne Tonic Tau S",
            "AetherCortex --ne-tonic-tau-s (default 20.0)",
            0.0f, 200.0f, false, { neTonicTauS }, { neTonicTauS = it }),
        Param("ne_phasic_scale", "Neuromodulatory nuclei", "Ne Phasic Scale",
            "AetherCortex --ne-phasic-scale (default 3.0)",
            0.0f, 30.0f, false, { nePhasicScale }, { nePhasicScale = it }),
        Param("vta_channels", "Neuromodulatory nuclei", "Vta Channels",
            "AetherCortex --vta-channels (default 12)",
            0.0f, 120.0f, true, { vtaChannels.toFloat() }, { vtaChannels = it.toInt() }),
        Param("vta_per", "Neuromodulatory nuclei", "Vta Per",
            "AetherCortex --vta-per (default 10)",
            0.0f, 100.0f, true, { vtaPer.toFloat() }, { vtaPer = it.toInt() }),
        Param("vta_tau_min", "Neuromodulatory nuclei", "Vta Tau Min",
            "AetherCortex --vta-tau-min (default 0.15)",
            0.0f, 1.5f, false, { vtaTauMin }, { vtaTauMin = it }),
        Param("vta_tau_max", "Neuromodulatory nuclei", "Vta Tau Max",
            "AetherCortex --vta-tau-max (default 0.85)",
            0.0f, 8.5f, false, { vtaTauMax }, { vtaTauMax = it }),
        Param("da_bias_pa", "Neuromodulatory nuclei", "Da Bias Pa",
            "AetherCortex --da-bias-pa (default 100.0)",
            0.0f, 1000.0f, false, { daBiasPa }, { daBiasPa = it }),
        Param("vta_w_pa", "Neuromodulatory nuclei", "Vta W Pa",
            "AetherCortex --vta-w-pa (default 220.0)",
            0.0f, 2200.0f, false, { vtaWPa }, { vtaWPa = it }),
        Param("vta_base_ms", "Neuromodulatory nuclei", "Vta Base Ms",
            "AetherCortex --vta-base-ms (default 300)",
            0.0f, 3000.0f, true, { vtaBaseMs.toFloat() }, { vtaBaseMs = it.toInt() }),
        Param("vta_response_ms", "Neuromodulatory nuclei", "Vta Response Ms",
            "AetherCortex --vta-response-ms (default 300)",
            0.0f, 3000.0f, true, { vtaResponseMs.toFloat() }, { vtaResponseMs = it.toInt() }),
        Param("vta_rpe_hz", "Neuromodulatory nuclei", "Vta Rpe Hz",
            "AetherCortex --vta-rpe-hz (default 24.0)",
            0.0f, 240.0f, false, { vtaRpeHz }, { vtaRpeHz = it }),
        Param("vta_dip_hz", "Neuromodulatory nuclei", "Vta Dip Hz",
            "AetherCortex --vta-dip-hz (default 2.2)",
            0.0f, 22.0f, false, { vtaDipHz }, { vtaDipHz = it }),
        Param("vta_value_rate", "Neuromodulatory nuclei", "Vta Value Rate",
            "AetherCortex --vta-value-rate (default 0.08)",
            0.0f, 1.0f, false, { vtaValueRate }, { vtaValueRate = it }),
        Param("vta_cue_pa", "Neuromodulatory nuclei", "Vta Cue Pa",
            "AetherCortex --vta-cue-pa (default 120.0)",
            0.0f, 1200.0f, false, { vtaCuePa }, { vtaCuePa = it }),
        Param("lhb_bias_pa", "Neuromodulatory nuclei", "Lhb Bias Pa",
            "AetherCortex --lhb-bias-pa (default 72.0)",
            0.0f, 720.0f, false, { lhbBiasPa }, { lhbBiasPa = it }),
        Param("lhb_aversive_pa", "Neuromodulatory nuclei", "Lhb Aversive Pa",
            "AetherCortex --lhb-aversive-pa (default 200.0)",
            0.0f, 2000.0f, false, { lhbAversivePa }, { lhbAversivePa = it }),
        Param("lhb_rmtg", "Neuromodulatory nuclei", "Lhb Rmtg",
            "AetherCortex --lhb-rmtg (default 120.0)",
            0.0f, 1200.0f, false, { lhbRmtg }, { lhbRmtg = it }),
        Param("rmtg_bias_pa", "Neuromodulatory nuclei", "Rmtg Bias Pa",
            "AetherCortex --rmtg-bias-pa (default 20.0)",
            0.0f, 200.0f, false, { rmtgBiasPa }, { rmtgBiasPa = it }),
        Param("rmtg_da", "Neuromodulatory nuclei", "Rmtg Da",
            "AetherCortex --rmtg-da (default 50.0)",
            0.0f, 500.0f, false, { rmtgDa }, { rmtgDa = it }),
        Param("da_ref_hz", "Neuromodulatory nuclei", "Da Ref Hz",
            "AetherCortex --da-ref-hz (default 9.0)",
            0.0f, 90.0f, false, { daRefHz }, { daRefHz = it }),
    )

    private fun params6(): List<Param> = listOf(
        Param("da_uptake_ms", "Neuromodulatory nuclei", "Da Uptake Ms",
            "AetherCortex --da-uptake-ms (default 150.0)",
            0.0f, 1500.0f, false, { daUptakeMs }, { daUptakeMs = it }),
        Param("da_tonic_tau_s", "Neuromodulatory nuclei", "Da Tonic Tau S",
            "AetherCortex --da-tonic-tau-s (default 20.0)",
            0.0f, 200.0f, false, { daTonicTauS }, { daTonicTauS = it }),
        Param("drn_bias_pa", "Neuromodulatory nuclei", "Drn Bias Pa",
            "AetherCortex --drn-bias-pa (default 106.0)",
            0.0f, 1060.0f, false, { drnBiasPa }, { drnBiasPa = it }),
        Param("drn_reward_pa", "Neuromodulatory nuclei", "Drn Reward Pa",
            "AetherCortex --drn-reward-pa (default 50.0)",
            0.0f, 500.0f, false, { drnRewardPa }, { drnRewardPa = it }),
        Param("drn_lhb", "Neuromodulatory nuclei", "Drn Lhb",
            "AetherCortex --drn-lhb (default 1500.0)",
            0.0f, 15000.0f, false, { drnLhb }, { drnLhb = it }),
        Param("drn_1a_pa", "Neuromodulatory nuclei", "Drn 1A Pa",
            "AetherCortex --drn-1a-pa (default 60.0)",
            0.0f, 600.0f, false, { drn1APa }, { drn1APa = it }),
        Param("kd_5ht1a_auto", "Neuromodulatory nuclei", "Kd 5Ht1A Auto",
            "AetherCortex --kd-5ht1a-auto (default 0.35)",
            0.0f, 3.5f, false, { kd5Ht1AAuto }, { kd5Ht1AAuto = it }),
        Param("drn_orx_pa", "Neuromodulatory nuclei", "Drn Orx Pa",
            "AetherCortex --drn-orx-pa (default 15.0)",
            0.0f, 150.0f, false, { drnOrxPa }, { drnOrxPa = it }),
        Param("drn_vlpo_pa", "Neuromodulatory nuclei", "Drn Vlpo Pa",
            "AetherCortex --drn-vlpo-pa (default 40.0)",
            0.0f, 400.0f, false, { drnVlpoPa }, { drnVlpoPa = it }),
        Param("drn_ref_hz", "Neuromodulatory nuclei", "Drn Ref Hz",
            "AetherCortex --drn-ref-hz (default 3.0)",
            0.0f, 30.0f, false, { drnRefHz }, { drnRefHz = it }),
        Param("sert_uptake_ms", "Neuromodulatory nuclei", "Sert Uptake Ms",
            "AetherCortex --sert-uptake-ms (default 600.0)",
            0.0f, 6000.0f, false, { sertUptakeMs }, { sertUptakeMs = it }),
        Param("sero_tonic_tau_s", "Neuromodulatory nuclei", "Sero Tonic Tau S",
            "AetherCortex --sero-tonic-tau-s (default 30.0)",
            0.0f, 300.0f, false, { seroTonicTauS }, { seroTonicTauS = it }),
        Param("sero_phasic_scale", "Neuromodulatory nuclei", "Sero Phasic Scale",
            "AetherCortex --sero-phasic-scale (default 3.0)",
            0.0f, 30.0f, false, { seroPhasicScale }, { seroPhasicScale = it }),
        Param("bf_bias_pa", "Neuromodulatory nuclei", "Bf Bias Pa",
            "AetherCortex --bf-bias-pa (default 95.0)",
            0.0f, 950.0f, false, { bfBiasPa }, { bfBiasPa = it }),
        Param("bf_drive_pa", "Neuromodulatory nuclei", "Bf Drive Pa",
            "AetherCortex --bf-drive-pa (default 120.0)",
            0.0f, 1200.0f, false, { bfDrivePa }, { bfDrivePa = it }),
        Param("bf_orx_pa", "Neuromodulatory nuclei", "Bf Orx Pa",
            "AetherCortex --bf-orx-pa (default 20.0)",
            0.0f, 200.0f, false, { bfOrxPa }, { bfOrxPa = it }),
        Param("bf_a1_pa", "Neuromodulatory nuclei", "Bf A1 Pa",
            "AetherCortex --bf-a1-pa (default 60.0)",
            0.0f, 600.0f, false, { bfA1Pa }, { bfA1Pa = it }),
        Param("bf_vlpo_pa", "Neuromodulatory nuclei", "Bf Vlpo Pa",
            "AetherCortex --bf-vlpo-pa (default 40.0)",
            0.0f, 400.0f, false, { bfVlpoPa }, { bfVlpoPa = it }),
        Param("bf_ref_hz", "Neuromodulatory nuclei", "Bf Ref Hz",
            "AetherCortex --bf-ref-hz (default 10.0)",
            0.0f, 100.0f, false, { bfRefHz }, { bfRefHz = it }),
        Param("ach_uptake_ms", "Neuromodulatory nuclei", "Ach Uptake Ms",
            "AetherCortex --ach-uptake-ms (default 100.0)",
            0.0f, 1000.0f, false, { achUptakeMs }, { achUptakeMs = it }),
        Param("tmn_bias_pa", "Neuromodulatory nuclei", "Tmn Bias Pa",
            "AetherCortex --tmn-bias-pa (default 47.0)",
            0.0f, 470.0f, false, { tmnBiasPa }, { tmnBiasPa = it }),
        Param("tmn_orx_pa", "Neuromodulatory nuclei", "Tmn Orx Pa",
            "AetherCortex --tmn-orx-pa (default 30.0)",
            0.0f, 300.0f, false, { tmnOrxPa }, { tmnOrxPa = it }),
        Param("tmn_vlpo_pa", "Neuromodulatory nuclei", "Tmn Vlpo Pa",
            "AetherCortex --tmn-vlpo-pa (default 60.0)",
            0.0f, 600.0f, false, { tmnVlpoPa }, { tmnVlpoPa = it }),
        Param("tmn_ref_hz", "Neuromodulatory nuclei", "Tmn Ref Hz",
            "AetherCortex --tmn-ref-hz (default 4.0)",
            0.0f, 40.0f, false, { tmnRefHz }, { tmnRefHz = it }),
        Param("ha_uptake_ms", "Neuromodulatory nuclei", "Ha Uptake Ms",
            "AetherCortex --ha-uptake-ms (default 2000.0)",
            0.0f, 20000.0f, false, { haUptakeMs }, { haUptakeMs = it }),
        Param("ha_thalamic_tc", "Neuromodulatory nuclei", "Ha Thalamic Tc",
            "AetherCortex --ha-thalamic-tc (default 0.6)",
            0.0f, 6.0f, false, { haThalamicTc }, { haThalamicTc = it }),
        Param("kd_h1", "Neuromodulatory nuclei", "Kd H1",
            "AetherCortex --kd-h1 (default 0.4)",
            0.0f, 4.0f, false, { kdH1 }, { kdH1 = it }),
        Param("orx_bias_pa", "Neuromodulatory nuclei", "Orx Bias Pa",
            "AetherCortex --orx-bias-pa (default 85.0)",
            0.0f, 850.0f, false, { orxBiasPa }, { orxBiasPa = it }),
        Param("orx_arousal_pa", "Neuromodulatory nuclei", "Orx Arousal Pa",
            "AetherCortex --orx-arousal-pa (default 25.0)",
            0.0f, 250.0f, false, { orxArousalPa }, { orxArousalPa = it }),
        Param("orx_a1_pa", "Neuromodulatory nuclei", "Orx A1 Pa",
            "AetherCortex --orx-a1-pa (default 30.0)",
            0.0f, 300.0f, false, { orxA1Pa }, { orxA1Pa = it }),
        Param("orx_vlpo_pa", "Neuromodulatory nuclei", "Orx Vlpo Pa",
            "AetherCortex --orx-vlpo-pa (default 50.0)",
            0.0f, 500.0f, false, { orxVlpoPa }, { orxVlpoPa = it }),
        Param("orx_ref_hz", "Neuromodulatory nuclei", "Orx Ref Hz",
            "AetherCortex --orx-ref-hz (default 8.0)",
            0.0f, 80.0f, false, { orxRefHz }, { orxRefHz = it }),
        Param("orx_uptake_ms", "Neuromodulatory nuclei", "Orx Uptake Ms",
            "AetherCortex --orx-uptake-ms (default 3000.0)",
            0.0f, 30000.0f, false, { orxUptakeMs }, { orxUptakeMs = it }),
        Param("kd_ox", "Neuromodulatory nuclei", "Kd Ox",
            "AetherCortex --kd-ox (default 0.4)",
            0.0f, 4.0f, false, { kdOx }, { kdOx = it }),
        Param("vlpo_bias_pa", "Neuromodulatory nuclei", "Vlpo Bias Pa",
            "AetherCortex --vlpo-bias-pa (default 42.0)",
            0.0f, 420.0f, false, { vlpoBiasPa }, { vlpoBiasPa = it }),
        Param("vlpo_a2a_pa", "Neuromodulatory nuclei", "Vlpo A2A Pa",
            "AetherCortex --vlpo-a2a-pa (default 88.0)",
            0.0f, 880.0f, false, { vlpoA2APa }, { vlpoA2APa = it }),
        Param("vlpo_wake_pa", "Neuromodulatory nuclei", "Vlpo Wake Pa",
            "AetherCortex --vlpo-wake-pa (default 108.0)",
            0.0f, 1080.0f, false, { vlpoWakePa }, { vlpoWakePa = it }),
        Param("vlpo_sleep_pa", "Neuromodulatory nuclei", "Vlpo Sleep Pa",
            "AetherCortex --vlpo-sleep-pa (default 80.0)",
            0.0f, 800.0f, false, { vlpoSleepPa }, { vlpoSleepPa = it }),
        Param("vlpo_ref_hz", "Neuromodulatory nuclei", "Vlpo Ref Hz",
            "AetherCortex --vlpo-ref-hz (default 8.0)",
            0.0f, 80.0f, false, { vlpoRefHz }, { vlpoRefHz = it }),
        Param("orx_scn_pa", "Neuromodulatory nuclei", "Orx Scn Pa",
            "AetherCortex --orx-scn-pa (default 18.0)",
            0.0f, 180.0f, false, { orxScnPa }, { orxScnPa = it }),
        Param("vlpo_scn_pa", "Neuromodulatory nuclei", "Vlpo Scn Pa",
            "AetherCortex --vlpo-scn-pa (default 18.0)",
            0.0f, 180.0f, false, { vlpoScnPa }, { vlpoScnPa = it }),
        Param("lc_rem_pa", "Neuromodulatory nuclei", "Lc Rem Pa",
            "AetherCortex --lc-rem-pa (default 120.0)",
            0.0f, 1200.0f, false, { lcRemPa }, { lcRemPa = it }),
        Param("drn_rem_pa", "Neuromodulatory nuclei", "Drn Rem Pa",
            "AetherCortex --drn-rem-pa (default 120.0)",
            0.0f, 1200.0f, false, { drnRemPa }, { drnRemPa = it }),
        Param("tmn_rem_pa", "Neuromodulatory nuclei", "Tmn Rem Pa",
            "AetherCortex --tmn-rem-pa (default 60.0)",
            0.0f, 600.0f, false, { tmnRemPa }, { tmnRemPa = it }),
        Param("bf_rem_pa", "Neuromodulatory nuclei", "Bf Rem Pa",
            "AetherCortex --bf-rem-pa (default 60.0)",
            0.0f, 600.0f, false, { bfRemPa }, { bfRemPa = it }),
        Param("ado_rise_h", "Sleep pressure, endocannabinoids and peptides", "Ado Rise H",
            "AetherCortex --ado-rise-h (default 18.2)",
            0.0f, 182.0f, false, { adoRiseH }, { adoRiseH = it }),
        Param("ado_decay_h", "Sleep pressure, endocannabinoids and peptides", "Ado Decay H",
            "AetherCortex --ado-decay-h (default 4.2)",
            0.0f, 42.0f, false, { adoDecayH }, { adoDecayH = it }),
        Param("ado_activity", "Sleep pressure, endocannabinoids and peptides", "Ado Activity",
            "AetherCortex --ado-activity (default 0.5)",
            0.0f, 5.0f, false, { adoActivity }, { adoActivity = it }),
        Param("kd_ado_a1", "Sleep pressure, endocannabinoids and peptides", "Kd Ado A1",
            "AetherCortex --kd-ado-a1 (default 0.5)",
            0.0f, 5.0f, false, { kdAdoA1 }, { kdAdoA1 = it }),
        Param("kd_ado_a2a", "Sleep pressure, endocannabinoids and peptides", "Kd Ado A2A",
            "AetherCortex --kd-ado-a2a (default 0.6)",
            0.0f, 6.0f, false, { kdAdoA2A }, { kdAdoA2A = it }),
        Param("ado_plasticity", "Sleep pressure, endocannabinoids and peptides", "Ado Plasticity",
            "AetherCortex --ado-plasticity (default 0.4)",
            0.0f, 4.0f, false, { adoPlasticity }, { adoPlasticity = it }),
        Param("ecb_release", "Sleep pressure, endocannabinoids and peptides", "Ecb Release",
            "AetherCortex --ecb-release (default 0.02)",
            0.0f, 1.0f, false, { ecbRelease }, { ecbRelease = it }),
        Param("ecb_tau_ms", "Sleep pressure, endocannabinoids and peptides", "Ecb Tau Ms",
            "AetherCortex --ecb-tau-ms (default 15000.0)",
            0.0f, 150000.0f, false, { ecbTauMs }, { ecbTauMs = it }),
        Param("kd_cb1", "Sleep pressure, endocannabinoids and peptides", "Kd Cb1",
            "AetherCortex --kd-cb1 (default 0.3)",
            0.0f, 3.0f, false, { kdCb1 }, { kdCb1 = it }),
        Param("ecb_dsi", "Sleep pressure, endocannabinoids and peptides", "Ecb Dsi",
            "AetherCortex --ecb-dsi (default 0.6)",
            0.0f, 6.0f, false, { ecbDsi }, { ecbDsi = it }),
        Param("ecb_dse", "Sleep pressure, endocannabinoids and peptides", "Ecb Dse",
            "AetherCortex --ecb-dse (default 0.25)",
            0.0f, 2.5f, false, { ecbDse }, { ecbDse = it }),
        Param("opi_base", "Sleep pressure, endocannabinoids and peptides", "Opi Base",
            "AetherCortex --opi-base (default 0.2)",
            0.0f, 2.0f, false, { opiBase }, { opiBase = it }),
        Param("opi_release", "Sleep pressure, endocannabinoids and peptides", "Opi Release",
            "AetherCortex --opi-release (default 0.6)",
            0.0f, 6.0f, false, { opiRelease }, { opiRelease = it }),
        Param("opi_tau_s", "Sleep pressure, endocannabinoids and peptides", "Opi Tau S",
            "AetherCortex --opi-tau-s (default 30.0)",
            0.0f, 300.0f, false, { opiTauS }, { opiTauS = it }),
        Param("kd_mu", "Sleep pressure, endocannabinoids and peptides", "Kd Mu",
            "AetherCortex --kd-mu (default 0.4)",
            0.0f, 4.0f, false, { kdMu }, { kdMu = it }),
        Param("opi_liking", "Sleep pressure, endocannabinoids and peptides", "Opi Liking",
            "AetherCortex --opi-liking (default 1.0)",
            0.0f, 10.0f, false, { opiLiking }, { opiLiking = it }),
        Param("want_da_gain", "Sleep pressure, endocannabinoids and peptides", "Want Da Gain",
            "AetherCortex --want-da-gain (default 1.0)",
            0.0f, 10.0f, false, { wantDaGain }, { wantDaGain = it }),
        Param("oxt_release", "Sleep pressure, endocannabinoids and peptides", "Oxt Release",
            "AetherCortex --oxt-release (default 0.5)",
            0.0f, 5.0f, false, { oxtRelease }, { oxtRelease = it }),
        Param("oxt_tau_s", "Sleep pressure, endocannabinoids and peptides", "Oxt Tau S",
            "AetherCortex --oxt-tau-s (default 120.0)",
            0.0f, 1200.0f, false, { oxtTauS }, { oxtTauS = it }),
        Param("kd_otr", "Sleep pressure, endocannabinoids and peptides", "Kd Otr",
            "AetherCortex --kd-otr (default 0.4)",
            0.0f, 4.0f, false, { kdOtr }, { kdOtr = it }),
        Param("oxt_fear", "Sleep pressure, endocannabinoids and peptides", "Oxt Fear",
            "AetherCortex --oxt-fear (default 0.5)",
            0.0f, 5.0f, false, { oxtFear }, { oxtFear = it }),
        Param("oxt_social", "Sleep pressure, endocannabinoids and peptides", "Oxt Social",
            "AetherCortex --oxt-social (default 0.5)",
            0.0f, 5.0f, false, { oxtSocial }, { oxtSocial = it }),
        Param("avp_release", "Sleep pressure, endocannabinoids and peptides", "Avp Release",
            "AetherCortex --avp-release (default 0.4)",
            0.0f, 4.0f, false, { avpRelease }, { avpRelease = it }),
        Param("avp_tau_s", "Sleep pressure, endocannabinoids and peptides", "Avp Tau S",
            "AetherCortex --avp-tau-s (default 120.0)",
            0.0f, 1200.0f, false, { avpTauS }, { avpTauS = it }),
        Param("kd_v1a", "Sleep pressure, endocannabinoids and peptides", "Kd V1A",
            "AetherCortex --kd-v1a (default 0.4)",
            0.0f, 4.0f, false, { kdV1A }, { kdV1A = it }),
        Param("avp_fear", "Sleep pressure, endocannabinoids and peptides", "Avp Fear",
            "AetherCortex --avp-fear (default 0.4)",
            0.0f, 4.0f, false, { avpFear }, { avpFear = it }),
        Param("avp_acth", "Sleep pressure, endocannabinoids and peptides", "Avp Acth",
            "AetherCortex --avp-acth (default 0.6)",
            0.0f, 6.0f, false, { avpActh }, { avpActh = it }),
        Param("pvn_bias_pa", "Sleep pressure, endocannabinoids and peptides", "Pvn Bias Pa",
            "AetherCortex --pvn-bias-pa (default 55.0)",
            0.0f, 550.0f, false, { pvnBiasPa }, { pvnBiasPa = it }),
        Param("pvn_stress_pa", "Sleep pressure, endocannabinoids and peptides", "Pvn Stress Pa",
            "AetherCortex --pvn-stress-pa (default 150.0)",
            0.0f, 1500.0f, false, { pvnStressPa }, { pvnStressPa = it }),
        Param("pvn_gr_pa", "Sleep pressure, endocannabinoids and peptides", "Pvn Gr Pa",
            "AetherCortex --pvn-gr-pa (default 80.0)",
            0.0f, 800.0f, false, { pvnGrPa }, { pvnGrPa = it }),
        Param("pvn_ref_hz", "Sleep pressure, endocannabinoids and peptides", "Pvn Ref Hz",
            "AetherCortex --pvn-ref-hz (default 30.0)",
            0.0f, 300.0f, false, { pvnRefHz }, { pvnRefHz = it }),
        Param("crf_tau_s", "Sleep pressure, endocannabinoids and peptides", "Crf Tau S",
            "AetherCortex --crf-tau-s (default 60.0)",
            0.0f, 600.0f, false, { crfTauS }, { crfTauS = it }),
        Param("acth_tau_s", "Sleep pressure, endocannabinoids and peptides", "Acth Tau S",
            "AetherCortex --acth-tau-s (default 900.0)",
            0.0f, 9000.0f, false, { acthTauS }, { acthTauS = it }),
        Param("cort_tau_s", "Sleep pressure, endocannabinoids and peptides", "Cort Tau S",
            "AetherCortex --cort-tau-s (default 1800.0)",
            0.0f, 18000.0f, false, { cortTauS }, { cortTauS = it }),
        Param("cort_gain", "Sleep pressure, endocannabinoids and peptides", "Cort Gain",
            "AetherCortex --cort-gain (default 1.0)",
            0.0f, 10.0f, false, { cortGain }, { cortGain = it }),
        Param("adrenal_growth", "Sleep pressure, endocannabinoids and peptides", "Adrenal Growth",
            "AetherCortex --adrenal-growth (default 3.0)",
            0.0f, 30.0f, false, { adrenalGrowth }, { adrenalGrowth = it }),
        Param("adrenal_tau_h", "Sleep pressure, endocannabinoids and peptides", "Adrenal Tau H",
            "AetherCortex --adrenal-tau-h (default 72.0)",
            0.0f, 720.0f, false, { adrenalTauH }, { adrenalTauH = it }),
        Param("kd_gr", "Sleep pressure, endocannabinoids and peptides", "Kd Gr",
            "AetherCortex --kd-gr (default 0.5)",
            0.0f, 5.0f, false, { kdGr }, { kdGr = it }),
        Param("hpa_uptake2", "Sleep pressure, endocannabinoids and peptides", "Hpa Uptake2",
            "AetherCortex --hpa-uptake2 (default 0.8)",
            0.0f, 8.0f, false, { hpaUptake2 }, { hpaUptake2 = it }),
        Param("rcp_desens", "Sleep pressure, endocannabinoids and peptides", "Rcp Desens",
            "AetherCortex --rcp-desens (default 0.6)",
            0.0f, 6.0f, false, { rcpDesens }, { rcpDesens = it }),
        Param("rcp_desens_tau_s", "Sleep pressure, endocannabinoids and peptides", "Rcp Desens Tau S",
            "AetherCortex --rcp-desens-tau-s (default 300.0)",
            0.0f, 3000.0f, false, { rcpDesensTauS }, { rcpDesensTauS = it }),
        Param("rcp_reg_tau_h", "Sleep pressure, endocannabinoids and peptides", "Rcp Reg Tau H",
            "AetherCortex --rcp-reg-tau-h (default 24.0)",
            0.0f, 240.0f, false, { rcpRegTauH }, { rcpRegTauH = it }),
        Param("rcp_set", "Sleep pressure, endocannabinoids and peptides", "Rcp Set",
            "AetherCortex --rcp-set (default 0.3)",
            0.0f, 3.0f, false, { rcpSet }, { rcpSet = it }),
        Param("rcp_setpoint_tau_h", "Sleep pressure, endocannabinoids and peptides", "Rcp Setpoint Tau H",
            "AetherCortex --rcp-setpoint-tau-h (default 336.0)",
            0.0f, 3360.0f, false, { rcpSetpointTauH }, { rcpSetpointTauH = it }),
        Param("rcp_calibrate_h", "Sleep pressure, endocannabinoids and peptides", "Rcp Calibrate H",
            "AetherCortex --rcp-calibrate-h (default 24.0)",
            0.0f, 240.0f, false, { rcpCalibrateH }, { rcpCalibrateH = it }),
        Param("rcp_max", "Sleep pressure, endocannabinoids and peptides", "Rcp Max",
            "AetherCortex --rcp-max (default 2.0)",
            0.0f, 20.0f, false, { rcpMax }, { rcpMax = it }),
        Param("ado_pfc", "Sleep pressure, endocannabinoids and peptides", "Ado Pfc",
            "AetherCortex --ado-pfc (default 0.15)",
            0.0f, 1.5f, false, { adoPfc }, { adoPfc = it }),
        Param("hpa_scn", "Sleep pressure, endocannabinoids and peptides", "Hpa Scn",
            "AetherCortex --hpa-scn (default 0.06)",
            0.0f, 1.0f, false, { hpaScn }, { hpaScn = it }),
        Param("sleep_seed", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Seed",
            "AetherCortex --sleep-seed (default 37)",
            0.0f, 370.0f, true, { sleepSeed.toFloat() }, { sleepSeed = it.toInt() }),
        Param("sleep_step_min", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Step Min",
            "AetherCortex --sleep-step-min (default 2.0)",
            0.0f, 20.0f, false, { sleepStepMin }, { sleepStepMin = it }),
        Param("clock_tau_h", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Tau H",
            "AetherCortex --clock-tau-h (default 24.2)",
            0.0f, 242.0f, false, { clockTauH }, { clockTauH = it }),
        Param("clock_mu", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Mu",
            "AetherCortex --clock-mu (default 0.13)",
            0.0f, 1.3f, false, { clockMu }, { clockMu = it }),
        Param("clock_q", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Q",
            "AetherCortex --clock-q (default 0.3333333333333333)",
            0.0f, 3.333333333333333f, false, { clockQ }, { clockQ = it }),
        Param("clock_k", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock K",
            "AetherCortex --clock-k (default 0.55)",
            0.0f, 5.5f, false, { clockK }, { clockK = it }),
        Param("clock_alpha0", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Alpha0",
            "AetherCortex --clock-alpha0 (default 0.05)",
            0.0f, 1.0f, false, { clockAlpha0 }, { clockAlpha0 = it }),
        Param("clock_beta", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Beta",
            "AetherCortex --clock-beta (default 0.03)",
            0.0f, 1.0f, false, { clockBeta }, { clockBeta = it }),
        Param("clock_p", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock P",
            "AetherCortex --clock-p (default 0.5)",
            0.0f, 5.0f, false, { clockP }, { clockP = it }),
        Param("clock_i0", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock I0",
            "AetherCortex --clock-i0 (default 9500.0)",
            0.0f, 95000.0f, false, { clockI0 }, { clockI0 = it }),
        Param("clock_g", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock G",
            "AetherCortex --clock-g (default 19.875)",
            0.0f, 198.75f, false, { clockG }, { clockG = it }),
        Param("clock_dt_h", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Dt H",
            "AetherCortex --clock-dt-h (default 0.05)",
            0.0f, 1.0f, false, { clockDtH }, { clockDtH = it }),
        Param("clock_day_lux", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Day Lux",
            "AetherCortex --clock-day-lux (default 1000.0)",
            0.0f, 10000.0f, false, { clockDayLux }, { clockDayLux = it }),
        Param("clock_evening_lux", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Evening Lux",
            "AetherCortex --clock-evening-lux (default 150.0)",
            0.0f, 1500.0f, false, { clockEveningLux }, { clockEveningLux = it }),
        Param("clock_dawn_h", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Dawn H",
            "AetherCortex --clock-dawn-h (default 7.0)",
            0.0f, 70.0f, false, { clockDawnH }, { clockDawnH = it }),
        Param("clock_dusk_h", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Dusk H",
            "AetherCortex --clock-dusk-h (default 19.0)",
            0.0f, 190.0f, false, { clockDuskH }, { clockDuskH = it }),
        Param("clock_start_h", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Start H",
            "AetherCortex --clock-start-h (default 7.0)",
            0.0f, 70.0f, false, { clockStartH }, { clockStartH = it }),
        Param("clock_entrain_days", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Entrain Days",
            "AetherCortex --clock-entrain-days (default 30)",
            0.0f, 300.0f, true, { clockEntrainDays.toFloat() }, { clockEntrainDays = it.toInt() }),
        Param("clock_entrain_step_h", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Entrain Step H",
            "AetherCortex --clock-entrain-step-h (default 0.25)",
            0.0f, 2.5f, false, { clockEntrainStepH }, { clockEntrainStepH = it }),
        Param("clock_dim_lux", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Clock Dim Lux",
            "AetherCortex --clock-dim-lux (default 10.0)",
            0.0f, 100.0f, false, { clockDimLux }, { clockDimLux = it }),
        Param("remon_bias_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remon Bias Pa",
            "AetherCortex --remon-bias-pa (default 58.0)",
            0.0f, 580.0f, false, { remonBiasPa }, { remonBiasPa = it }),
        Param("remon_p_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remon P Pa",
            "AetherCortex --remon-p-pa (default 80.0)",
            0.0f, 800.0f, false, { remonPPa }, { remonPPa = it }),
        Param("remon_clock_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remon Clock Pa",
            "AetherCortex --remon-clock-pa (default 20.0)",
            0.0f, 200.0f, false, { remonClockPa }, { remonClockPa = it }),
        Param("remon_mono_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remon Mono Pa",
            "AetherCortex --remon-mono-pa (default 80.0)",
            0.0f, 800.0f, false, { remonMonoPa }, { remonMonoPa = it }),
        Param("remon_off_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remon Off Pa",
            "AetherCortex --remon-off-pa (default 30.0)",
            0.0f, 300.0f, false, { remonOffPa }, { remonOffPa = it }),
        Param("remon_a1_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remon A1 Pa",
            "AetherCortex --remon-a1-pa (default 45.0)",
            0.0f, 450.0f, false, { remonA1Pa }, { remonA1Pa = it }),
        Param("remoff_bias_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remoff Bias Pa",
            "AetherCortex --remoff-bias-pa (default 80.0)",
            0.0f, 800.0f, false, { remoffBiasPa }, { remoffBiasPa = it }),
        Param("remoff_orx_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remoff Orx Pa",
            "AetherCortex --remoff-orx-pa (default 40.0)",
            0.0f, 400.0f, false, { remoffOrxPa }, { remoffOrxPa = it }),
        Param("remoff_vlpo_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remoff Vlpo Pa",
            "AetherCortex --remoff-vlpo-pa (default 10.0)",
            0.0f, 100.0f, false, { remoffVlpoPa }, { remoffVlpoPa = it }),
        Param("remoff_on_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remoff On Pa",
            "AetherCortex --remoff-on-pa (default 60.0)",
            0.0f, 600.0f, false, { remoffOnPa }, { remoffOnPa = it }),
        Param("remoff_ado_pa", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Remoff Ado Pa",
            "AetherCortex --remoff-ado-pa (default 10.0)",
            0.0f, 100.0f, false, { remoffAdoPa }, { remoffAdoPa = it }),
        Param("kd_vlpo_gaba", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Kd Vlpo Gaba",
            "AetherCortex --kd-vlpo-gaba (default 0.12)",
            0.0f, 1.2f, false, { kdVlpoGaba }, { kdVlpoGaba = it }),
        Param("rem_ref_hz", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Rem Ref Hz",
            "AetherCortex --rem-ref-hz (default 8.0)",
            0.0f, 80.0f, false, { remRefHz }, { remRefHz = it }),
        Param("rem_gaba_ms", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Rem Gaba Ms",
            "AetherCortex --rem-gaba-ms (default 50.0)",
            0.0f, 500.0f, false, { remGabaMs }, { remGabaMs = it }),
        Param("ppt_ach", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Ppt Ach",
            "AetherCortex --ppt-ach (default 0.5)",
            0.0f, 5.0f, false, { pptAch }, { pptAch = it }),
        Param("rem_p_rise_min", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Rem P Rise Min",
            "AetherCortex --rem-p-rise-min (default 70.0)",
            0.0f, 700.0f, false, { remPRiseMin }, { remPRiseMin = it }),
        Param("rem_p_fall_min", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Rem P Fall Min",
            "AetherCortex --rem-p-fall-min (default 16.0)",
            0.0f, 160.0f, false, { remPFallMin }, { remPFallMin = it }),
        Param("rem_p_start", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Rem P Start",
            "AetherCortex --rem-p-start (default 0.3)",
            0.0f, 3.0f, false, { remPStart }, { remPStart = it }),
        Param("n1_min", "Sleep: the clock, the REM switch, the sleep circuit and the night", "N1 Min",
            "AetherCortex --n1-min (default 4.0)",
            0.0f, 40.0f, false, { n1Min }, { n1Min = it }),
        Param("n3_ado", "Sleep: the clock, the REM switch, the sleep circuit and the night", "N3 Ado",
            "AetherCortex --n3-ado (default 0.4)",
            0.0f, 4.0f, false, { n3Ado }, { n3Ado = it }),
        Param("n3_latency_min", "Sleep: the clock, the REM switch, the sleep circuit and the night", "N3 Latency Min",
            "AetherCortex --n3-latency-min (default 10.0)",
            0.0f, 100.0f, false, { n3LatencyMin }, { n3LatencyMin = it }),
        Param("sleep_replay_fraction", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Replay Fraction",
            "AetherCortex --sleep-replay-fraction (default 0.05)",
            0.0f, 1.0f, false, { sleepReplayFraction }, { sleepReplayFraction = it }),
        Param("sleep_replay_max", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Replay Max",
            "AetherCortex --sleep-replay-max (default 200)",
            0.0f, 2000.0f, true, { sleepReplayMax.toFloat() }, { sleepReplayMax = it.toInt() }),
        Param("sleep_coupled_gain", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Coupled Gain",
            "AetherCortex --sleep-coupled-gain (default 0.4)",
            0.0f, 4.0f, false, { sleepCoupledGain }, { sleepCoupledGain = it }),
        Param("sleep_uncoupled_gain", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Uncoupled Gain",
            "AetherCortex --sleep-uncoupled-gain (default 0.04)",
            0.0f, 1.0f, false, { sleepUncoupledGain }, { sleepUncoupledGain = it }),
        Param("shy_rate", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Shy Rate",
            "AetherCortex --shy-rate (default 0.12)",
            0.0f, 1.2f, false, { shyRate }, { shyRate = it }),
        Param("shy_prune", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Shy Prune",
            "AetherCortex --shy-prune (default 0.01)",
            0.0f, 1.0f, false, { shyPrune }, { shyPrune = it }),
        Param("rem_depot_rate", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Rem Depot Rate",
            "AetherCortex --rem-depot-rate (default 0.35)",
            0.0f, 3.5f, false, { remDepotRate }, { remDepotRate = it }),
        Param("sleep_deprivation_arousal", "Sleep: the clock, the REM switch, the sleep circuit and the night", "Sleep Deprivation Arousal",
            "AetherCortex --sleep-deprivation-arousal (default 0.5)",
            0.0f, 5.0f, false, { sleepDeprivationArousal }, { sleepDeprivationArousal = it }),
        Param("body_seed", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Seed",
            "AetherCortex --body-seed (default 12)",
            0.0f, 120.0f, true, { bodySeed.toFloat() }, { bodySeed = it.toInt() }),
        Param("body_dt_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Dt Ms",
            "AetherCortex --body-dt-ms (default 5.0)",
            0.0f, 50.0f, false, { bodyDtMs }, { bodyDtMs = it }),
        Param("body_seconds", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Seconds",
            "AetherCortex --body-seconds (default 60.0)",
            0.0f, 600.0f, false, { bodySeconds }, { bodySeconds = it }),
        Param("body_pass_max_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Pass Max S",
            "AetherCortex --body-pass-max-s (default 10.0)",
            0.0f, 100.0f, false, { bodyPassMaxS }, { bodyPassMaxS = it }),
        Param("body_pass_min_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Pass Min S",
            "AetherCortex --body-pass-min-s (default 4.0)",
            0.0f, 40.0f, false, { bodyPassMinS }, { bodyPassMinS = it }),
        Param("resp_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Tau Ms",
            "AetherCortex --resp-tau-ms (default 80.0)",
            0.0f, 800.0f, false, { respTauMs }, { respTauMs = it }),
        Param("resp_tau_a_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Tau A Ms",
            "AetherCortex --resp-tau-a-ms (default 3000.0)",
            0.0f, 30000.0f, false, { respTauAMs }, { respTauAMs = it }),
        Param("resp_w", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp W",
            "AetherCortex --resp-w (default 6.0)",
            0.0f, 60.0f, false, { respW }, { respW = it }),
        Param("resp_b", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp B",
            "AetherCortex --resp-b (default 8.0)",
            0.0f, 80.0f, false, { respB }, { respB = it }),
        Param("resp_i0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp I0",
            "AetherCortex --resp-i0 (default -0.3)",
            -3.0f, 1.0f, false, { respI0 }, { respI0 = it }),
        Param("resp_co2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Co2",
            "AetherCortex --resp-co2 (default 0.18)",
            0.0f, 1.7999999999999998f, false, { respCo2 }, { respCo2 = it }),
        Param("resp_co2_ref", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Co2 Ref",
            "AetherCortex --resp-co2-ref (default 40.0)",
            0.0f, 400.0f, false, { respCo2Ref }, { respCo2Ref = it }),
        Param("resp_arousal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Arousal",
            "AetherCortex --resp-arousal (default 0.5)",
            0.0f, 5.0f, false, { respArousal }, { respArousal = it }),
        Param("resp_drive_max", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Drive Max",
            "AetherCortex --resp-drive-max (default 1.8)",
            0.0f, 18.0f, false, { respDriveMax }, { respDriveMax = it }),
        Param("resp_noise", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Resp Noise",
            "AetherCortex --resp-noise (default 0.15)",
            0.0f, 1.5f, false, { respNoise }, { respNoise = it }),
        Param("lung_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Lung Tau Ms",
            "AetherCortex --lung-tau-ms (default 350.0)",
            0.0f, 3500.0f, false, { lungTauMs }, { lungTauMs = it }),
        Param("tidal_l", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Tidal L",
            "AetherCortex --tidal-l (default 0.5)",
            0.0f, 5.0f, false, { tidalL }, { tidalL = it }),
        Param("tidal_co2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Tidal Co2",
            "AetherCortex --tidal-co2 (default 0.15)",
            0.0f, 1.5f, false, { tidalCo2 }, { tidalCo2 = it }),
        Param("co2_prod", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Co2 Prod",
            "AetherCortex --co2-prod (default 0.1)",
            0.0f, 1.0f, false, { co2Prod }, { co2Prod = it }),
        Param("co2_clear", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Co2 Clear",
            "AetherCortex --co2-clear (default 0.27)",
            0.0f, 2.7f, false, { co2Clear }, { co2Clear = it }),
        Param("heart_intrinsic_bpm", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Heart Intrinsic Bpm",
            "AetherCortex --heart-intrinsic-bpm (default 100.0)",
            0.0f, 1000.0f, false, { heartIntrinsicBpm }, { heartIntrinsicBpm = it }),
        Param("heart_beta", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Heart Beta",
            "AetherCortex --heart-beta (default 0.5)",
            0.0f, 5.0f, false, { heartBeta }, { heartBeta = it }),
        Param("heart_m2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Heart M2",
            "AetherCortex --heart-m2 (default 0.55)",
            0.0f, 5.5f, false, { heartM2 }, { heartM2 = it }),
        Param("symp_cardiac_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Symp Cardiac Tau Ms",
            "AetherCortex --symp-cardiac-tau-ms (default 2500.0)",
            0.0f, 25000.0f, false, { sympCardiacTauMs }, { sympCardiacTauMs = it }),
        Param("vagal_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Vagal Tau Ms",
            "AetherCortex --vagal-tau-ms (default 300.0)",
            0.0f, 3000.0f, false, { vagalTauMs }, { vagalTauMs = it }),
        Param("kd_beta1", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Kd Beta1",
            "AetherCortex --kd-beta1 (default 0.4)",
            0.0f, 4.0f, false, { kdBeta1 }, { kdBeta1 = it }),
        Param("kd_m2_heart", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Kd M2 Heart",
            "AetherCortex --kd-m2-heart (default 0.4)",
            0.0f, 4.0f, false, { kdM2Heart }, { kdM2Heart = it }),
        Param("stroke_ml", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Stroke Ml",
            "AetherCortex --stroke-ml (default 70.0)",
            0.0f, 700.0f, false, { strokeMl }, { strokeMl = it }),
        Param("stroke_beta", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Stroke Beta",
            "AetherCortex --stroke-beta (default 0.35)",
            0.0f, 3.5f, false, { strokeBeta }, { strokeBeta = it }),
        Param("eject_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Eject S",
            "AetherCortex --eject-s (default 0.3)",
            0.0f, 3.0f, false, { ejectS }, { ejectS = it }),
        Param("wk_c", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wk C",
            "AetherCortex --wk-c (default 1.5)",
            0.0f, 15.0f, false, { wkC }, { wkC = it }),
        Param("wk_r0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wk R0",
            "AetherCortex --wk-r0 (default 0.72)",
            0.0f, 7.199999999999999f, false, { wkR0 }, { wkR0 = it }),
        Param("wk_alpha", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wk Alpha",
            "AetherCortex --wk-alpha (default 0.4)",
            0.0f, 4.0f, false, { wkAlpha }, { wkAlpha = it }),
        Param("vaso_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Vaso Tau Ms",
            "AetherCortex --vaso-tau-ms (default 4000.0)",
            0.0f, 40000.0f, false, { vasoTauMs }, { vasoTauMs = it }),
        Param("baro_p0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Baro P0",
            "AetherCortex --baro-p0 (default 60.0)",
            0.0f, 600.0f, false, { baroP0 }, { baroP0 = it }),
        Param("baro_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Baro Gain",
            "AetherCortex --baro-gain (default 0.02)",
            0.0f, 1.0f, false, { baroGain }, { baroGain = it }),
        Param("aut_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Aut Tau Ms",
            "AetherCortex --aut-tau-ms (default 50.0)",
            0.0f, 500.0f, false, { autTauMs }, { autTauMs = it }),
        Param("nts_w", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Nts W",
            "AetherCortex --nts-w (default 4.0)",
            0.0f, 40.0f, false, { ntsW }, { ntsW = it }),
        Param("cvlm_w", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Cvlm W",
            "AetherCortex --cvlm-w (default 2.0)",
            0.0f, 20.0f, false, { cvlmW }, { cvlmW = it }),
        Param("rvlm_i0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm I0",
            "AetherCortex --rvlm-i0 (default 0.4)",
            0.0f, 4.0f, false, { rvlmI0 }, { rvlmI0 = it }),
        Param("rvlm_cvlm", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm Cvlm",
            "AetherCortex --rvlm-cvlm (default 2.6)",
            0.0f, 26.0f, false, { rvlmCvlm }, { rvlmCvlm = it }),
        Param("rvlm_fear", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm Fear",
            "AetherCortex --rvlm-fear (default 1.6)",
            0.0f, 16.0f, false, { rvlmFear }, { rvlmFear = it }),
        Param("rvlm_stress", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm Stress",
            "AetherCortex --rvlm-stress (default 1.2)",
            0.0f, 12.0f, false, { rvlmStress }, { rvlmStress = it }),
        Param("rvlm_arousal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm Arousal",
            "AetherCortex --rvlm-arousal (default 1.0)",
            0.0f, 10.0f, false, { rvlmArousal }, { rvlmArousal = it }),
        Param("rvlm_activity", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm Activity",
            "AetherCortex --rvlm-activity (default 1.6)",
            0.0f, 16.0f, false, { rvlmActivity }, { rvlmActivity = it }),
        Param("na_activity", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na Activity",
            "AetherCortex --na-activity (default 1.4)",
            0.0f, 14.0f, false, { naActivity }, { naActivity = it }),
        Param("rvlm_co2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Rvlm Co2",
            "AetherCortex --rvlm-co2 (default 0.03)",
            0.0f, 1.0f, false, { rvlmCo2 }, { rvlmCo2 = it }),
        Param("na_i0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na I0",
            "AetherCortex --na-i0 (default -0.4)",
            -4.0f, 1.0f, false, { naI0 }, { naI0 = it }),
        Param("na_nts", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na Nts",
            "AetherCortex --na-nts (default 2.4)",
            0.0f, 24.0f, false, { naNts }, { naNts = it }),
        Param("inspired_co2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Inspired Co2",
            "AetherCortex --inspired-co2 (default 38.0)",
            0.0f, 380.0f, false, { inspiredCo2 }, { inspiredCo2 = it }),
        Param("iso_beta2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Iso Beta2",
            "AetherCortex --iso-beta2 (default 0.45)",
            0.0f, 4.5f, false, { isoBeta2 }, { isoBeta2 = it }),
        Param("na_insp", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na Insp",
            "AetherCortex --na-insp (default 1.6)",
            0.0f, 16.0f, false, { naInsp }, { naInsp = it }),
        Param("na_fear", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na Fear",
            "AetherCortex --na-fear (default 1.6)",
            0.0f, 16.0f, false, { naFear }, { naFear = it }),
        Param("na_arousal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na Arousal",
            "AetherCortex --na-arousal (default 0.8)",
            0.0f, 8.0f, false, { naArousal }, { naArousal = it }),
        Param("na_safety", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Na Safety",
            "AetherCortex --na-safety (default 0.8)",
            0.0f, 8.0f, false, { naSafety }, { naSafety = it }),
        Param("sudo_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Sudo Tau Ms",
            "AetherCortex --sudo-tau-ms (default 1200.0)",
            0.0f, 12000.0f, false, { sudoTauMs }, { sudoTauMs = it }),
        Param("sudo_fear", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Sudo Fear",
            "AetherCortex --sudo-fear (default 2.5)",
            0.0f, 25.0f, false, { sudoFear }, { sudoFear = it }),
        Param("sudo_arousal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Sudo Arousal",
            "AetherCortex --sudo-arousal (default 1.2)",
            0.0f, 12.0f, false, { sudoArousal }, { sudoArousal = it }),
    )

    private fun params7(): List<Param> = listOf(
        Param("sudo_i0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Sudo I0",
            "AetherCortex --sudo-i0 (default -2.0)",
            -20.0f, 1.0f, false, { sudoI0 }, { sudoI0 = it }),
        Param("epi_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Epi Tau S",
            "AetherCortex --epi-tau-s (default 120.0)",
            0.0f, 1200.0f, false, { epiTauS }, { epiTauS = it }),
        Param("epi_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Epi Gain",
            "AetherCortex --epi-gain (default 0.8)",
            0.0f, 8.0f, false, { epiGain }, { epiGain = it }),
        Param("body_step_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Step S",
            "AetherCortex --body-step-s (default 60.0)",
            0.0f, 600.0f, false, { bodyStepS }, { bodyStepS = it }),
        Param("body_mass_kg", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Body Mass Kg",
            "AetherCortex --body-mass-kg (default 60.0)",
            0.0f, 600.0f, false, { bodyMassKg }, { bodyMassKg = it }),
        Param("bmr_kcal_day", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Bmr Kcal Day",
            "AetherCortex --bmr-kcal-day (default 1400.0)",
            0.0f, 14000.0f, false, { bmrKcalDay }, { bmrKcalDay = it }),
        Param("activity_kcal_day", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Activity Kcal Day",
            "AetherCortex --activity-kcal-day (default 500.0)",
            0.0f, 5000.0f, false, { activityKcalDay }, { activityKcalDay = it }),
        Param("bmr_sleep", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Bmr Sleep",
            "AetherCortex --bmr-sleep (default 0.9)",
            0.0f, 9.0f, false, { bmrSleep }, { bmrSleep = it }),
        Param("glu_basal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glu Basal",
            "AetherCortex --glu-basal (default 5.0)",
            0.0f, 50.0f, false, { gluBasal }, { gluBasal = it }),
        Param("glu_vol_l", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glu Vol L",
            "AetherCortex --glu-vol-l (default 12.0)",
            0.0f, 120.0f, false, { gluVolL }, { gluVolL = it }),
        Param("glu_brain_mg_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glu Brain Mg S",
            "AetherCortex --glu-brain-mg-s (default 1.4)",
            0.0f, 14.0f, false, { gluBrainMgS }, { gluBrainMgS = it }),
        Param("glu_tissue_mg_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glu Tissue Mg S",
            "AetherCortex --glu-tissue-mg-s (default 1.6)",
            0.0f, 16.0f, false, { gluTissueMgS }, { gluTissueMgS = it }),
        Param("hgp_mg_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Hgp Mg S",
            "AetherCortex --hgp-mg-s (default 3.0)",
            0.0f, 30.0f, false, { hgpMgS }, { hgpMgS = it }),
        Param("hgp_insulin", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Hgp Insulin",
            "AetherCortex --hgp-insulin (default 0.8)",
            0.0f, 8.0f, false, { hgpInsulin }, { hgpInsulin = it }),
        Param("hgp_glucagon", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Hgp Glucagon",
            "AetherCortex --hgp-glucagon (default 1.2)",
            0.0f, 12.0f, false, { hgpGlucagon }, { hgpGlucagon = it }),
        Param("hgp_epi", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Hgp Epi",
            "AetherCortex --hgp-epi (default 0.8)",
            0.0f, 8.0f, false, { hgpEpi }, { hgpEpi = it }),
        Param("hgp_cort", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Hgp Cort",
            "AetherCortex --hgp-cort (default 0.4)",
            0.0f, 4.0f, false, { hgpCort }, { hgpCort = it }),
        Param("insulin_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Insulin Tau S",
            "AetherCortex --insulin-tau-s (default 600.0)",
            0.0f, 6000.0f, false, { insulinTauS }, { insulinTauS = it }),
        Param("insulin_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Insulin Gain",
            "AetherCortex --insulin-gain (default 0.6)",
            0.0f, 6.0f, false, { insulinGain }, { insulinGain = it }),
        Param("glucagon_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glucagon Tau S",
            "AetherCortex --glucagon-tau-s (default 600.0)",
            0.0f, 6000.0f, false, { glucagonTauS }, { glucagonTauS = it }),
        Param("glucagon_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glucagon Gain",
            "AetherCortex --glucagon-gain (default 0.5)",
            0.0f, 5.0f, false, { glucagonGain }, { glucagonGain = it }),
        Param("glycogen_g", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Glycogen G",
            "AetherCortex --glycogen-g (default 90.0)",
            0.0f, 900.0f, false, { glycogenG }, { glycogenG = it }),
        Param("gut_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Gut Tau S",
            "AetherCortex --gut-tau-s (default 3600.0)",
            0.0f, 36000.0f, false, { gutTauS }, { gutTauS = it }),
        Param("absorb_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Absorb Tau S",
            "AetherCortex --absorb-tau-s (default 5400.0)",
            0.0f, 54000.0f, false, { absorbTauS }, { absorbTauS = it }),
        Param("meal_kcal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Meal Kcal",
            "AetherCortex --meal-kcal (default 650.0)",
            0.0f, 6500.0f, false, { mealKcal }, { mealKcal = it }),
        Param("meal_carb_frac", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Meal Carb Frac",
            "AetherCortex --meal-carb-frac (default 0.5)",
            0.0f, 5.0f, false, { mealCarbFrac }, { mealCarbFrac = it }),
        Param("ghrelin_rise_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Ghrelin Rise H",
            "AetherCortex --ghrelin-rise-h (default 4.0)",
            0.0f, 40.0f, false, { ghrelinRiseH }, { ghrelinRiseH = it }),
        Param("ghrelin_fall_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Ghrelin Fall H",
            "AetherCortex --ghrelin-fall-h (default 0.5)",
            0.0f, 5.0f, false, { ghrelinFallH }, { ghrelinFallH = it }),
        Param("ghrelin_circ", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Ghrelin Circ",
            "AetherCortex --ghrelin-circ (default 0.25)",
            0.0f, 2.5f, false, { ghrelinCirc }, { ghrelinCirc = it }),
        Param("leptin_per_kg", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Leptin Per Kg",
            "AetherCortex --leptin-per-kg (default 0.08)",
            0.0f, 1.0f, false, { leptinPerKg }, { leptinPerKg = it }),
        Param("hunger_eat", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Hunger Eat",
            "AetherCortex --hunger-eat (default 0.6)",
            0.0f, 6.0f, false, { hungerEat }, { hungerEat = it }),
        Param("satiety_gut", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Satiety Gut",
            "AetherCortex --satiety-gut (default 2.0)",
            0.0f, 20.0f, false, { satietyGut }, { satietyGut = it }),
        Param("water_loss_l_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Water Loss L H",
            "AetherCortex --water-loss-l-h (default 0.09)",
            0.0f, 1.0f, false, { waterLossLH }, { waterLossLH = it }),
        Param("sweat_l_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Sweat L H",
            "AetherCortex --sweat-l-h (default 0.6)",
            0.0f, 6.0f, false, { sweatLH }, { sweatLH = it }),
        Param("osm_per_l", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Osm Per L",
            "AetherCortex --osm-per-l (default 7.5)",
            0.0f, 75.0f, false, { osmPerL }, { osmPerL = it }),
        Param("osm_set", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Osm Set",
            "AetherCortex --osm-set (default 287.0)",
            0.0f, 2870.0f, false, { osmSet }, { osmSet = it }),
        Param("thirst_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Thirst Gain",
            "AetherCortex --thirst-gain (default 0.12)",
            0.0f, 1.2f, false, { thirstGain }, { thirstGain = it }),
        Param("thirst_drink", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Thirst Drink",
            "AetherCortex --thirst-drink (default 0.3)",
            0.0f, 3.0f, false, { thirstDrink }, { thirstDrink = it }),
        Param("drink_l", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Drink L",
            "AetherCortex --drink-l (default 0.25)",
            0.0f, 2.5f, false, { drinkL }, { drinkL = it }),
        Param("osm_avp_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Osm Avp Gain",
            "AetherCortex --osm-avp-gain (default 0.1)",
            0.0f, 1.0f, false, { osmAvpGain }, { osmAvpGain = it }),
        Param("temp_set", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Temp Set",
            "AetherCortex --temp-set (default 36.9)",
            0.0f, 369.0f, false, { tempSet }, { tempSet = it }),
        Param("temp_circ", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Temp Circ",
            "AetherCortex --temp-circ (default 0.35)",
            0.0f, 3.5f, false, { tempCirc }, { tempCirc = it }),
        Param("temp_prog", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Temp Prog",
            "AetherCortex --temp-prog (default 0.4)",
            0.0f, 4.0f, false, { tempProg }, { tempProg = it }),
        Param("temp_mel", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Temp Mel",
            "AetherCortex --temp-mel (default 0.15)",
            0.0f, 1.5f, false, { tempMel }, { tempMel = it }),
        Param("heat_cap_kj_k", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Heat Cap Kj K",
            "AetherCortex --heat-cap-kj-k (default 210.0)",
            0.0f, 2100.0f, false, { heatCapKjK }, { heatCapKjK = it }),
        Param("skin_k", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Skin K",
            "AetherCortex --skin-k (default 0.0035)",
            0.0f, 1.0f, false, { skinK }, { skinK = it }),
        Param("skin_k_dilated", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Skin K Dilated",
            "AetherCortex --skin-k-dilated (default 0.012)",
            0.0f, 1.0f, false, { skinKDilated }, { skinKDilated = it }),
        Param("ambient_c", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Ambient C",
            "AetherCortex --ambient-c (default 28.0)",
            0.0f, 280.0f, false, { ambientC }, { ambientC = it }),
        Param("shiver_kw", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Shiver Kw",
            "AetherCortex --shiver-kw (default 0.25)",
            0.0f, 2.5f, false, { shiverKw }, { shiverKw = it }),
        Param("shiver_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Shiver Gain",
            "AetherCortex --shiver-gain (default 2.0)",
            0.0f, 20.0f, false, { shiverGain }, { shiverGain = it }),
        Param("vaso_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Vaso Gain",
            "AetherCortex --vaso-gain (default 3.0)",
            0.0f, 30.0f, false, { vasoGain }, { vasoGain = it }),
        Param("sweat_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Sweat Gain",
            "AetherCortex --sweat-gain (default 2.0)",
            0.0f, 20.0f, false, { sweatGain }, { sweatGain = it }),
        Param("tsh_tau_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Tsh Tau H",
            "AetherCortex --tsh-tau-h (default 6.0)",
            0.0f, 60.0f, false, { tshTauH }, { tshTauH = it }),
        Param("t3_tau_d", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "T3 Tau D",
            "AetherCortex --t3-tau-d (default 2.0)",
            0.0f, 20.0f, false, { t3TauD }, { t3TauD = it }),
        Param("trh_cold", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Trh Cold",
            "AetherCortex --trh-cold (default 0.15)",
            0.0f, 1.5f, false, { trhCold }, { trhCold = it }),
        Param("trh_cort", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Trh Cort",
            "AetherCortex --trh-cort (default 0.4)",
            0.0f, 4.0f, false, { trhCort }, { trhCort = it }),
        Param("t3_bmr", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "T3 Bmr",
            "AetherCortex --t3-bmr (default 0.4)",
            0.0f, 4.0f, false, { t3Bmr }, { t3Bmr = it }),
        Param("t3_heart", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "T3 Heart",
            "AetherCortex --t3-heart (default 0.15)",
            0.0f, 1.5f, false, { t3Heart }, { t3Heart = it }),
        Param("mel_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Mel Tau S",
            "AetherCortex --mel-tau-s (default 1800.0)",
            0.0f, 18000.0f, false, { melTauS }, { melTauS = it }),
        Param("mel_lux_half", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Mel Lux Half",
            "AetherCortex --mel-lux-half (default 30.0)",
            0.0f, 300.0f, false, { melLuxHalf }, { melLuxHalf = it }),
        Param("mel_vlpo_pa", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Mel Vlpo Pa",
            "AetherCortex --mel-vlpo-pa (default 5.0)",
            0.0f, 50.0f, false, { melVlpoPa }, { melVlpoPa = it }),
        Param("fol_growth_d", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Fol Growth D",
            "AetherCortex --fol-growth-d (default 0.045)",
            0.0f, 1.0f, false, { folGrowthD }, { folGrowthD = it }),
        Param("fol_fsh_min", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Fol Fsh Min",
            "AetherCortex --fol-fsh-min (default 0.35)",
            0.0f, 3.5f, false, { folFshMin }, { folFshMin = it }),
        Param("e2_base", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "E2 Base",
            "AetherCortex --e2-base (default 0.1)",
            0.0f, 1.0f, false, { e2Base }, { e2Base = it }),
        Param("e2_fol", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "E2 Fol",
            "AetherCortex --e2-fol (default 0.9)",
            0.0f, 9.0f, false, { e2Fol }, { e2Fol = it }),
        Param("surge_e2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Surge E2",
            "AetherCortex --surge-e2 (default 0.75)",
            0.0f, 7.5f, false, { surgeE2 }, { surgeE2 = it }),
        Param("surge_hold_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Surge Hold H",
            "AetherCortex --surge-hold-h (default 36.0)",
            0.0f, 360.0f, false, { surgeHoldH }, { surgeHoldH = it }),
        Param("surge_h", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Surge H",
            "AetherCortex --surge-h (default 24.0)",
            0.0f, 240.0f, false, { surgeH }, { surgeH = it }),
        Param("luteal_d", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Luteal D",
            "AetherCortex --luteal-d (default 13.0)",
            0.0f, 130.0f, false, { lutealD }, { lutealD = it }),
        Param("fsh_e2", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Fsh E2",
            "AetherCortex --fsh-e2 (default 0.6)",
            0.0f, 6.0f, false, { fshE2 }, { fshE2 = it }),
        Param("fsh_p4", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Fsh P4",
            "AetherCortex --fsh-p4 (default 0.9)",
            0.0f, 9.0f, false, { fshP4 }, { fshP4 = it }),
        Param("fsh_tau_d", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Fsh Tau D",
            "AetherCortex --fsh-tau-d (default 1.0)",
            0.0f, 10.0f, false, { fshTauD }, { fshTauD = it }),
        Param("cycle_start_day", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Cycle Start Day",
            "AetherCortex --cycle-start-day (default 3.0)",
            0.0f, 30.0f, false, { cycleStartDay }, { cycleStartDay = it }),
        Param("car_crf", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Car Crf",
            "AetherCortex --car-crf (default 0.12)",
            0.0f, 1.2f, false, { carCrf }, { carCrf = it }),
        Param("dmh_morning", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Dmh Morning",
            "AetherCortex --dmh-morning (default 3.0)",
            0.0f, 30.0f, false, { dmhMorning }, { dmhMorning = it }),
        Param("car_tau_s", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Car Tau S",
            "AetherCortex --car-tau-s (default 1800.0)",
            0.0f, 18000.0f, false, { carTauS }, { carTauS = it }),
        Param("car_cort_basal", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Car Cort Basal",
            "AetherCortex --car-cort-basal (default 0.033)",
            0.0f, 1.0f, false, { carCortBasal }, { carCortBasal = it }),
        Param("kd_mr", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Kd Mr",
            "AetherCortex --kd-mr (default 0.05)",
            0.0f, 1.0f, false, { kdMr }, { kdMr = it }),
        Param("mr_pfc", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Mr Pfc",
            "AetherCortex --mr-pfc (default 0.3)",
            0.0f, 3.0f, false, { mrPfc }, { mrPfc = it }),
        Param("gr_pfc", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Gr Pfc",
            "AetherCortex --gr-pfc (default 0.5)",
            0.0f, 5.0f, false, { grPfc }, { grPfc = it }),
        Param("mr_hpc", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Mr Hpc",
            "AetherCortex --mr-hpc (default 0.3)",
            0.0f, 3.0f, false, { mrHpc }, { mrHpc = it }),
        Param("gr_hpc", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Gr Hpc",
            "AetherCortex --gr-hpc (default 0.6)",
            0.0f, 6.0f, false, { grHpc }, { grHpc = it }),
        Param("insula_rate", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Insula Rate",
            "AetherCortex --insula-rate (default 0.05)",
            0.0f, 1.0f, false, { insulaRate }, { insulaRate = it }),
        Param("insula_var_tau", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Insula Var Tau",
            "AetherCortex --insula-var-tau (default 20.0)",
            0.0f, 200.0f, false, { insulaVarTau }, { insulaVarTau = it }),
        Param("insula_var_floor", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Insula Var Floor",
            "AetherCortex --insula-var-floor (default 0.02)",
            0.0f, 1.0f, false, { insulaVarFloor }, { insulaVarFloor = it }),
        Param("insula_z0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Insula Z0",
            "AetherCortex --insula-z0 (default 2.0)",
            0.0f, 20.0f, false, { insulaZ0 }, { insulaZ0 = it }),
        Param("intero_salience", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Intero Salience",
            "AetherCortex --intero-salience (default 0.4)",
            0.0f, 4.0f, false, { interoSalience }, { interoSalience = it }),
        Param("intero_lc", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Intero Lc",
            "AetherCortex --intero-lc (default 0.3)",
            0.0f, 3.0f, false, { interoLc }, { interoLc = it }),
        Param("wm_j1", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm J1",
            "AetherCortex --wm-j1 (default 8.7)",
            0.0f, 87.0f, false, { wmJ1 }, { wmJ1 = it }),
        Param("wm_j0", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm J0",
            "AetherCortex --wm-j0 (default 1.0)",
            0.0f, 10.0f, false, { wmJ0 }, { wmJ0 = it }),
        Param("wm_tau_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Tau Ms",
            "AetherCortex --wm-tau-ms (default 20.0)",
            0.0f, 200.0f, false, { wmTauMs }, { wmTauMs = it }),
        Param("wm_dt_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Dt Ms",
            "AetherCortex --wm-dt-ms (default 2.0)",
            0.0f, 20.0f, false, { wmDtMs }, { wmDtMs = it }),
        Param("wm_bias", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Bias",
            "AetherCortex --wm-bias (default -0.2)",
            -2.0f, 1.0f, false, { wmBias }, { wmBias = it }),
        Param("wm_cue", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Cue",
            "AetherCortex --wm-cue (default 1.5)",
            0.0f, 15.0f, false, { wmCue }, { wmCue = it }),
        Param("wm_cue_kappa", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Cue Kappa",
            "AetherCortex --wm-cue-kappa (default 4.0)",
            0.0f, 40.0f, false, { wmCueKappa }, { wmCueKappa = it }),
        Param("wm_cue_ms", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Cue Ms",
            "AetherCortex --wm-cue-ms (default 250.0)",
            0.0f, 2500.0f, false, { wmCueMs }, { wmCueMs = it }),
        Param("wm_noise", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Noise",
            "AetherCortex --wm-noise (default 1.5)",
            0.0f, 15.0f, false, { wmNoise }, { wmNoise = it }),
        Param("wm_alive", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Alive",
            "AetherCortex --wm-alive (default 0.1)",
            0.0f, 1.0f, false, { wmAlive }, { wmAlive = it }),
        Param("wm_tolerance_deg", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Tolerance Deg",
            "AetherCortex --wm-tolerance-deg (default 20.0)",
            0.0f, 200.0f, false, { wmToleranceDeg }, { wmToleranceDeg = it }),
        Param("wm_ach", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Wm Ach",
            "AetherCortex --wm-ach (default 0.3)",
            0.0f, 3.0f, false, { wmAch }, { wmAch = it }),
        Param("avatar_slump_fatigue", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Avatar Slump Fatigue",
            "AetherCortex --avatar-slump-fatigue (default 0.6)",
            0.0f, 6.0f, false, { avatarSlumpFatigue }, { avatarSlumpFatigue = it }),
        Param("avatar_flush_gain", "Body: breathing, heart, reflexes, metabolism, hormones and interoception", "Avatar Flush Gain",
            "AetherCortex --avatar-flush-gain (default 1.5)",
            0.0f, 15.0f, false, { avatarFlushGain }, { avatarFlushGain = it }),
        Param("neuromod_enabled", "Toggles", "Neuromod Enabled",
            "AetherCortex --no-neuromodulation (on by default): 1 = on, 0 = the connectome as before",
            0.0f, 1.0f, true, { if (neuromodEnabled) 1f else 0f }, { neuromodEnabled = it >= 0.5f }),
        Param("text_saccade_enabled", "Toggles", "Text Saccade Enabled",
            "AetherCortex --no-text-saccade (on by default)",
            0.0f, 1.0f, true, { if (textSaccadeEnabled) 1f else 0f }, { textSaccadeEnabled = it >= 0.5f }),
        Param("akef_auto_merge", "Toggles", "Akef Auto Merge",
            "AetherCortex --akef-auto-merge (off by default)",
            0.0f, 1.0f, true, { if (akefAutoMerge) 1f else 0f }, { akefAutoMerge = it >= 0.5f }),
        Param("microcircuit", "Toggles", "Microcircuit",
            "AetherCortex --no-microcircuit (on by default): 1 = cortical microcircuits (Phase 3), 0 = point-neuron regions with signed weights",
            0.0f, 1.0f, true, { if (microcircuit) 1f else 0f }, { microcircuit = it >= 0.5f }),
        Param("dendrites", "Toggles", "Dendrites",
            "AetherCortex --no-dendrites (on by default): 1 = two-compartment pyramids (Phase 4), 0 = point somata",
            0.0f, 1.0f, true, { if (dendrites) 1f else 0f }, { dendrites = it >= 0.5f }),
        Param("loops", "Toggles", "Loops",
            "AetherCortex --no-loops (on by default): 1 = thalamic nuclei, basal-ganglia loops and the cerebellum proper (Phase 6), 0 = the old subcortex",
            0.0f, 1.0f, true, { if (loops) 1f else 0f }, { loops = it >= 0.5f }),
        Param("memory_systems", "Toggles", "Memory Systems",
            "AetherCortex --no-memory-systems (on by default): 1 = hippocampal formation, amygdala circuits, prefrontal subdivisions, salience network (Phase 7)",
            0.0f, 1.0f, true, { if (memorySystems) 1f else 0f }, { memorySystems = it >= 0.5f }),
        Param("sensory_systems", "Toggles", "Sensory Systems",
            "AetherCortex --no-sensory-systems (on by default): 1 = retina, V1 orientation columns, ventral and dorsal streams, saccades, A1 core/belt/parabelt, the STS, S1 (Phase 8)",
            0.0f, 1.0f, true, { if (sensorySystems) 1f else 0f }, { sensorySystems = it >= 0.5f }),
        Param("language_motor", "Toggles", "Language Motor",
            "AetherCortex --no-language-motor (on by default): 1 = the dorsal stream and arcuate, the ATL hub, DIVA's error maps, M1, premotor cortex, the spinal cord, saccades and the face (Phase 9)",
            0.0f, 1.0f, true, { if (languageMotor) 1f else 0f }, { languageMotor = it >= 0.5f }),
        Param("chemistry", "Toggles", "Chemistry",
            "AetherCortex --no-chemistry (on by default): 1 = the neuromodulators' nuclei, adenosine, the peptides and the stress axis, endocannabinoids and receptor regulation (Phase 10)",
            0.0f, 1.0f, true, { if (chemistry) 1f else 0f }, { chemistry = it >= 0.5f }),
        Param("sleep", "Toggles", "Sleep",
            "AetherCortex --no-sleep (on by default): 1 = the circadian clock, the REM switch, and a night that consolidates (spindle-coupled replay, downscaling, REM) (Phase 11)",
            0.0f, 1.0f, true, { if (sleep) 1f else 0f }, { sleep = it >= 0.5f }),
    )

    val STRING_PARAMS: List<StringParam> = listOf(
        StringParam("speech_reference_dir", "Speech vocoder and articulation", "Speech Reference Dir",
            "AetherCortex --speech-reference-dir (default dataset/speech)",
            { speechReferenceDir }, { speechReferenceDir = it }),
        StringParam("dataset_dir", "train.py", "Dataset Dir",
            "AetherCortex --dataset-dir (default dataset)",
            { datasetDir }, { datasetDir = it }),
        StringParam("model_dir", "train.py", "Model Dir",
            "AetherCortex --model-dir (default biological_model)",
            { modelDir }, { modelDir = it }),
        StringParam("validation_subdir", "Validation / testing", "Validation Subdir",
            "AetherCortex --validation-subdir (default validation)",
            { validationSubdir }, { validationSubdir = it }),
        StringParam("testing_subdir", "Validation / testing", "Testing Subdir",
            "AetherCortex --testing-subdir (default testing)",
            { testingSubdir }, { testingSubdir = it }),
        StringParam("use_text_model", "ANN baseline conversion (experimental)", "Use Text Model",
            "AetherCortex --use-text-model (default )",
            { useTextModel }, { useTextModel = it }),
        StringParam("dashboard_secret_key", "Dashboard", "Dashboard Secret Key",
            "AetherCortex --dashboard-secret-key (default biological_secret_key)",
            { dashboardSecretKey }, { dashboardSecretKey = it }),
        StringParam("dashboard_host", "Dashboard", "Dashboard Host",
            "AetherCortex --dashboard-host (default 0.0.0.0)",
            { dashboardHost }, { dashboardHost = it }),
        StringParam("dashboard_brain_image", "Dashboard", "Dashboard Brain Image",
            "AetherCortex --dashboard-brain-image (default diagnostics/web/assets/brain_lateral_view.png)",
            { dashboardBrainImage }, { dashboardBrainImage = it }),
        StringParam("stream_server_url", "Dashboard", "Stream Server Url",
            "AetherCortex --stream-server-url (default http://127.0.0.1:5005)",
            { streamServerUrl }, { streamServerUrl = it }),
        StringParam("plasticity_rule", "Synaptic plasticity", "Plasticity Rule",
            "AetherCortex --plasticity-rule (default triplet)",
            { plasticityRule }, { plasticityRule = it }),
    )

    val GROUPS: List<String> = PARAMS.map { it.group }.distinct()
    val STRING_GROUPS: List<String> = STRING_PARAMS.map { it.group }.distinct()

    // ── Persistence ─────────────────────────────────────────────────────────

    private const val PREFS = "aether_tuning"
    private const val STRING_PREFS = "aether_tuning_strings"

    fun load() {
        val p = PrismPlatform.host.prefs(PREFS)
        for (param in PARAMS) {
            if (!p.contains(param.key)) continue
            param.write(p.getFloat(param.key, param.read()).coerceIn(param.min, param.max))
        }
        val sp = PrismPlatform.host.prefs(STRING_PREFS)
        for (param in STRING_PARAMS) {
            if (!sp.contains(param.key)) continue
            param.write(sp.getString(param.key, param.read()) ?: param.read())
        }
    }

    fun save() {
        val p = PrismPlatform.host.prefs(PREFS)
        for (param in PARAMS) p.putFloat(param.key, param.read())
        p.flush()
        val sp = PrismPlatform.host.prefs(STRING_PREFS)
        for (param in STRING_PARAMS) sp.putString(param.key, param.read())
        sp.flush()
    }

    /** Restores every value to the built-in default. */
    fun resetToDefaults() {
        PrismPlatform.host.prefs(PREFS).clear()
        PrismPlatform.host.prefs(STRING_PREFS).clear()
        applyDefaults()
    }

    /** How many values differ from their default. Shown so drift is visible. */
    fun changedCount(): Int {
        var n = 0
        for ((i, param) in PARAMS.withIndex()) if (param.read() != DEFAULTS[i]) n++
        for ((i, param) in STRING_PARAMS.withIndex()) if (param.read() != STRING_DEFAULTS[i]) n++
        return n
    }

    private val DEFAULTS: FloatArray = FloatArray(PARAMS.size) { PARAMS[it].read() }
    private val STRING_DEFAULTS: List<String> = STRING_PARAMS.map { it.read() }

    private fun applyDefaults() {
        for ((i, param) in PARAMS.withIndex()) param.write(DEFAULTS[i])
        for ((i, param) in STRING_PARAMS.withIndex()) param.write(STRING_DEFAULTS[i])
    }
}
