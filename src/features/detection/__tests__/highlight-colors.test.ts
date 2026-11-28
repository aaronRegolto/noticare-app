import {
  colorForEvidence,
  createCombinationEvidenceSpans,
  createEvidenceTextSegments,
  createReasonColorMap,
} from '../highlight-colors';

describe('createReasonColorMap', () => {
  it('uses a distinct stable color for each reason in a result', () => {
    const colors = createReasonColorMap(['prize-or-reward-bait', 'personal-information-request', 'credential-request']);

    expect(new Set(Object.values(colors)).size).toBe(3);
    expect(createReasonColorMap(['prize-or-reward-bait', 'personal-information-request'])).toEqual({
      'prize-or-reward-bait': colors['prize-or-reward-bait'],
      'personal-information-request': colors['personal-information-request'],
    });
  });
});

describe('createCombinationEvidenceSpans', () => {
  it('adds a matching highlight across the evidence supporting a combination warning', () => {
    const spans = createCombinationEvidenceSpans(
      [
        { start: 10, end: 22, reasonCode: 'prize-or-reward-bait' },
        { start: 65, end: 94, reasonCode: 'personal-information-request' },
      ],
      ['prize-personal-information-combination'],
    );

    expect(spans).toContainEqual({
      start: 10,
      end: 94,
      reasonCode: 'prize-personal-information-combination',
    });
  });

  describe('createEvidenceTextSegments', () => {
    it('uses each warning sign color for its cue and keeps the combination tint between the cues', () => {
      const reasonColors = createReasonColorMap([
        'prize-or-reward-bait',
        'personal-information-request',
        'prize-personal-information-combination',
      ]);
      const segments = createEvidenceTextSegments(
        'Prize request details',
        [
          { start: 0, end: 5, reasonCode: 'prize-or-reward-bait' },
          { start: 14, end: 21, reasonCode: 'personal-information-request' },
        ],
        reasonColors,
        '#000000',
      );

      expect(segments).toEqual([
        {
          text: 'Prize',
          underlineColor: reasonColors['prize-or-reward-bait'],
          backgroundColor: 'rgba(180, 83, 9, 0.24)',
        },
        {
          text: ' request ',
          underlineColor: undefined,
          backgroundColor: 'rgba(109, 40, 217, 0.24)',
        },
        {
          text: 'details',
          underlineColor: reasonColors['personal-information-request'],
          backgroundColor: 'rgba(29, 78, 216, 0.24)',
        },
      ]);
    });
  });

  it('does not create a combination highlight unless each required cue is present', () => {
    const spans = createCombinationEvidenceSpans(
      [{ start: 10, end: 22, reasonCode: 'prize-or-reward-bait' }],
      ['prize-personal-information-combination'],
    );

    expect(spans).toHaveLength(1);
  });

  it('uses the warning color for a URL indicator on the corresponding URL highlight', () => {
    const colors = createReasonColorMap(['brand-with-unrelated-url']);

    expect(colorForEvidence('url', colors, '#000000')).toBe(colors['brand-with-unrelated-url']);
  });
});
