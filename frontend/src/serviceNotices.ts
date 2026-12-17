/** Native IDs retain raw source/trip suffixes, including underscores and punctuation. */
export function matchesNotice(tripId: string | undefined, notice: {
  feed_id?: string; id_viagem?: string; data_servico?: string; hora_inicio?: string; horario_fixo?: boolean | number;
}) {
  const {feed_id: feed, id_viagem: trip, data_servico: day, hora_inicio: start} = notice;
  if (!tripId || !feed || !trip || !day || !/^\d{8}$/.test(day)) return false;
  const prefix = `${day}_`, suffix = `_${feed}_${trip}`;
  if (!tripId.startsWith(prefix) || !tripId.endsWith(suffix) || tripId.length <= prefix.length + suffix.length) return false;
  const seconds = (value: string) => {
    if (!/^\d{2,3}:[0-5]\d(?::[0-5]\d)?$/.test(value)) return null;
    const [h,m,s = 0] = value.split(':').map(Number); return h*3600+m*60+s;
  };
  const actual = seconds(tripId.slice(prefix.length, -suffix.length));
  const expected = seconds(start ?? '');
  return actual !== null && (expected !== null ? actual === expected : notice.horario_fixo === true || notice.horario_fixo === 1);
}
