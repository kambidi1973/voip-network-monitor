package com.voipmonitor.analyzer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Mean Opinion Score (MOS) calculator implementing the ITU-T G.107 E-model.
 *
 * <p>The E-model computes the transmission rating factor R, which is then
 * mapped to the MOS-LQE (Listening Quality Estimated) scale. The R-factor
 * ranges from 0 (poor) to 100 (excellent), mapping to MOS 1.0-4.5.</p>
 *
 * <p>R = R0 - Is - Id - Ie_eff + A</p>
 * <ul>
 *   <li>R0 — base signal-to-noise ratio (default 93.2)</li>
 *   <li>Is — simultaneous impairment factor (default 1.41)</li>
 *   <li>Id — delay impairment factor</li>
 *   <li>Ie_eff — effective equipment impairment factor</li>
 *   <li>A — advantage factor (expectation, 0 for wireline)</li>
 * </ul>
 *
 * @author Gopala Rao Kambidi
 * @since 1.2.0
 * @see <a href="https://www.itu.int/rec/T-REC-G.107">ITU-T G.107</a>
 */
@Component
public class MosCalculator {

    private static final Logger log = LoggerFactory.getLogger(MosCalculator.class);

    /** Default base signal-to-noise ratio per G.107. */
    private static final double R0 = 93.2;

    /** Default simultaneous impairment factor. */
    private static final double IS = 1.41;

    /** Advantage factor — 0 for conventional wireline telephony. */
    private static final double A_FACTOR = 0.0;

    /**
     * Equipment impairment factors (Ie) for common VoIP codecs.
     * Values sourced from ITU-T G.113 Appendix I.
     */
    public enum Codec {
        G711_ULAW(0.0, 4.3),
        G711_ALAW(0.0, 4.3),
        G729(11.0, 19.0),
        G729A(11.0, 19.0),
        G722(0.0, 4.3),
        G723_1_53K(15.0, 16.1),
        G723_1_63K(15.0, 19.0),
        OPUS(0.0, 10.0),
        AMR_WB(0.0, 7.0),
        ILBC(11.0, 14.3);

        private final double ie;
        private final double bpl;

        Codec(double ie, double bpl) {
            this.ie = ie;
            this.bpl = bpl;
        }

        /** Equipment impairment factor at zero packet loss. */
        public double getIe() { return ie; }

        /** Packet-loss robustness factor (Bpl). */
        public double getBpl() { return bpl; }
    }

    /**
     * Calculates the R-factor from network parameters using the E-model.
     *
     * @param delayMs       one-way delay in milliseconds
     * @param packetLossPct packet loss percentage (0-100)
     * @param jitterMs      inter-arrival jitter in milliseconds
     * @param codec         codec in use
     * @return R-factor value (0-100)
     */
    public double calculateRFactor(double delayMs, double packetLossPct,
                                   double jitterMs, Codec codec) {
        double effectiveDelay = delayMs + jitterMs / 2.0;
        double id = calculateDelayImpairment(effectiveDelay);
        double ieEff = calculateEffectiveImpairment(codec, packetLossPct);

        double rFactor = R0 - IS - id - ieEff + A_FACTOR;
        rFactor = Math.max(0.0, Math.min(100.0, rFactor));

        log.debug("R-factor calculation: delay={}ms, loss={}%, jitter={}ms, codec={}, " +
                "Id={}, Ie_eff={}, R={}", delayMs, packetLossPct, jitterMs,
                codec.name(), id, ieEff, rFactor);

        return rFactor;
    }

    /**
     * Calculates the R-factor using default G.711 codec assumptions.
     *
     * @param delayMs       one-way delay in milliseconds
     * @param packetLossPct packet loss percentage (0-100)
     * @param jitterMs      inter-arrival jitter in milliseconds
     * @return R-factor value (0-100)
     */
    public double calculateRFactor(double delayMs, double packetLossPct, double jitterMs) {
        return calculateRFactor(delayMs, packetLossPct, jitterMs, Codec.G711_ULAW);
    }

    /**
     * Converts an R-factor to MOS-LQE using the G.107 formula.
     *
     * <p>For R < 0: MOS = 1.0<br>
     * For R > 100: MOS = 4.5<br>
     * Otherwise: MOS = 1 + 0.035*R + R*(R-60)*(100-R)*7e-6</p>
     *
     * @param rFactor the transmission rating factor (0-100)
     * @return MOS value (1.0-4.5)
     */
    public double rFactorToMos(double rFactor) {
        if (rFactor <= 0) return 1.0;
        if (rFactor >= 100) return 4.5;

        double mos = 1.0 + 0.035 * rFactor
                + rFactor * (rFactor - 60.0) * (100.0 - rFactor) * 7.0e-6;
        return Math.max(1.0, Math.min(4.5, mos));
    }

    /**
     * Calculates MOS directly from network parameters.
     *
     * @param delayMs       one-way delay in milliseconds
     * @param packetLossPct packet loss percentage (0-100)
     * @param jitterMs      inter-arrival jitter in milliseconds
     * @param codec         codec in use
     * @return MOS-LQE score (1.0-4.5)
     */
    public double calculateMos(double delayMs, double packetLossPct,
                               double jitterMs, Codec codec) {
        double rFactor = calculateRFactor(delayMs, packetLossPct, jitterMs, codec);
        return rFactorToMos(rFactor);
    }

    /**
     * Calculates MOS with default G.711 codec.
     *
     * @param delayMs       one-way delay in milliseconds
     * @param packetLossPct packet loss percentage (0-100)
     * @param jitterMs      inter-arrival jitter in milliseconds
     * @return MOS-LQE score (1.0-4.5)
     */
    public double calculateMos(double delayMs, double packetLossPct, double jitterMs) {
        return calculateMos(delayMs, packetLossPct, jitterMs, Codec.G711_ULAW);
    }

    /**
     * Calculates the delay impairment factor (Id) per G.107 Section 7.5.
     *
     * <p>Id increases linearly for delays up to 177.3ms and then grows
     * faster due to talker echo and interactive quality degradation.</p>
     *
     * @param effectiveDelayMs total mouth-to-ear delay in milliseconds
     * @return delay impairment factor
     */
    private double calculateDelayImpairment(double effectiveDelayMs) {
        if (effectiveDelayMs <= 0) return 0.0;

        double h = effectiveDelayMs - 177.3;
        double id;
        if (h < 0) {
            id = 0.024 * effectiveDelayMs
                    + 0.11 * (effectiveDelayMs - 177.3) * heaviside(h);
        } else {
            id = 0.024 * effectiveDelayMs + 0.11 * h;
        }
        return Math.max(0.0, id);
    }

    /**
     * Calculates the effective equipment impairment factor (Ie-eff)
     * per G.107 Section 7.6, accounting for codec type and packet loss.
     *
     * <p>Ie_eff = Ie + (95 - Ie) * Ppl / (Ppl + Bpl)</p>
     *
     * @param codec         codec type providing Ie and Bpl values
     * @param packetLossPct packet loss percentage (0-100)
     * @return effective equipment impairment factor
     */
    private double calculateEffectiveImpairment(Codec codec, double packetLossPct) {
        double ie = codec.getIe();
        double bpl = codec.getBpl();
        double ppl = Math.max(0.0, packetLossPct);

        return ie + (95.0 - ie) * ppl / (ppl + bpl);
    }

    /**
     * Heaviside step function.
     *
     * @param x input value
     * @return 0 if x < 0, 1 otherwise
     */
    private double heaviside(double x) {
        return x < 0 ? 0.0 : 1.0;
    }

    /**
     * Returns a qualitative label for the given MOS score.
     *
     * @param mos the MOS-LQE value
     * @return quality category string
     */
    public String getMosQualityLabel(double mos) {
        if (mos >= 4.3) return "Excellent";
        if (mos >= 4.0) return "Good";
        if (mos >= 3.6) return "Fair";
        if (mos >= 3.1) return "Poor";
        return "Bad";
    }
}
