const reasonHighlightPalette = ['#B45309', '#1D4ED8', '#6D28D9', '#0F766E', '#BE123C', '#4D7C0F', '#A21CAF', '#0369A1'];

const baitEvidenceCodes = [
  'prize-or-reward-bait',
  'refund-bait',
  'parcel-delivery-bait',
  'unpaid-bill-pressure',
  'government-aid-impersonation',
  'advance-fee-request',
];

const combinationEvidenceRequirements: Record<string, readonly (readonly string[])[]> = {
  'credential-link-combination': [['credential-request'], ['url']],
  'account-link-combination': [['account-warning'], ['url']],
  'link-pressure-combination': [['link-or-reply-pressure'], ['url']],
  'bait-link-combination': [baitEvidenceCodes, ['url']],
  'prize-personal-information-combination': [baitEvidenceCodes, ['personal-information-request']],
  'credential-urgency-combination': [['credential-request'], ['urgency-pressure']],
  'account-urgency-combination': [['account-warning'], ['urgency-pressure']],
  'government-coercion-combination': [['government-authority-threat'], ['government-benefit-freeze']],
  'bonus-offer-link-combination': [['high-value-bonus-offer'], ['url']],
};

export type HighlightRange = { start: number; end: number; reasonCode: string };
export type EvidenceTextSegment = {
  text: string;
  underlineColor?: string;
  backgroundColor?: string;
};

export function createReasonColorMap(reasonCodes: readonly string[]): Record<string, string> {
  const colors: Record<string, string> = {};
  for (const code of reasonCodes) {
    if (colors[code]) continue;
    colors[code] = reasonHighlightPalette[Object.keys(colors).length % reasonHighlightPalette.length];
  }
  return colors;
}

export function isCombinationReasonCode(reasonCode: string): boolean {
  return reasonCode.split(',').some((code) => code in combinationEvidenceRequirements);
}

export function createCombinationEvidenceSpans(
  highlights: readonly HighlightRange[],
  reasonCodes: readonly string[],
): HighlightRange[] {
  const sourceHighlights = [...highlights];
  const additions: HighlightRange[] = [];
  for (const code of new Set(reasonCodes)) {
    const requirements = combinationEvidenceRequirements[code];
    if (!requirements) continue;
    const supportingSpans = requirements.map((group) =>
      sourceHighlights.find((span) => span.reasonCode.split(',').some((evidenceCode) => group.includes(evidenceCode))),
    );
    if (supportingSpans.some((span) => !span)) continue;
    const spans = supportingSpans.filter((span): span is HighlightRange => Boolean(span));
    additions.push({
      start: Math.min(...spans.map((span) => span.start)),
      end: Math.max(...spans.map((span) => span.end)),
      reasonCode: code,
    });
  }
  return [...sourceHighlights, ...additions];
}

export function colorForEvidence(reasonCode: string, colors: Record<string, string>, fallback: string): string {
  for (const code of reasonCode.split(',')) {
    if (colors[code]) return colors[code];
  }
  if (reasonCode.split(',').includes('url')) {
    const urlReason = Object.keys(colors).find(
      (code) => code.startsWith('url-') || code === 'brand-with-unrelated-url',
    );
    if (urlReason) return colors[urlReason];
  }
  return fallback;
}

export function createEvidenceTextSegments(
  message: string,
  highlights: readonly HighlightRange[],
  reasonColors: Record<string, string>,
  fallbackColor: string,
): EvidenceTextSegment[] {
  const validHighlights = highlights.filter(
    (span) => span.start >= 0 && span.end <= message.length && span.end > span.start,
  );
  const ranges = createCombinationEvidenceSpans(validHighlights, Object.keys(reasonColors)).sort(
    (left, right) => left.start - right.start || left.end - right.end,
  );
  const boundaries = [...new Set([0, message.length, ...ranges.flatMap((span) => [span.start, span.end])])].sort(
    (left, right) => left - right,
  );
  const segments: EvidenceTextSegment[] = [];
  for (let index = 0; index < boundaries.length - 1; index += 1) {
    const start = boundaries[index];
    const end = boundaries[index + 1];
    if (start >= end) continue;
    const active = ranges.filter((span) => span.start <= start && span.end >= end);
    const combination = active.find((span) => isCombinationReasonCode(span.reasonCode));
    const evidence = active.find((span) => !isCombinationReasonCode(span.reasonCode));
    const combinationColor = combination
      ? colorForEvidence(combination.reasonCode, reasonColors, fallbackColor)
      : undefined;
    const underlineColor = evidence
      ? colorForEvidence(evidence.reasonCode, reasonColors, combinationColor ?? fallbackColor)
      : undefined;
    const backgroundColor = underlineColor
      ? tintHighlight(underlineColor)
      : combinationColor
        ? tintHighlight(combinationColor)
        : undefined;
    segments.push({ text: message.slice(start, end), underlineColor, backgroundColor });
  }
  return segments.length ? segments : [{ text: message }];
}

function tintHighlight(color: string) {
  const match = /^#([0-9a-f]{6})$/i.exec(color);
  if (!match) return color;
  const value = Number.parseInt(match[1], 16);
  const red = (value >> 16) & 255;
  const green = (value >> 8) & 255;
  const blue = value & 255;
  return `rgba(${red}, ${green}, ${blue}, 0.24)`;
}
