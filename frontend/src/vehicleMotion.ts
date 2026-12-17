/** Delayed interpolation between dated GPS observations on the exact trip. Never an ETA. */
export type MotionPoint = [number, number];
export type Observation = {
  point: MotionPoint;
  timestamp: number;
};
export type VehicleMotion = {
  points: MotionPoint[];
  distances: number[];
  start: number;
  end: number;
  speed: number;
  timestamp: number;
  receivedAt: number;
  duration: number;
};
const meters = (a: MotionPoint, b: MotionPoint) =>
  Math.hypot(
    (b[0] - a[0]) * 111320 * Math.cos(((a[1] + b[1]) * Math.PI) / 360),
    (b[1] - a[1]) * 111320,
  );
function projection(
  points: MotionPoint[],
  distances: number[],
  point: MotionPoint,
): number | null {
  const candidates: { at: number; error: number }[] = [];
  for (let i = 1; i < points.length; i++) {
    const a = points[i - 1],
      b = points[i],
      cos = Math.cos((point[1] * Math.PI) / 180);
    const dx = (b[0] - a[0]) * cos,
      dy = b[1] - a[1],
      length = dx * dx + dy * dy;
    if (length === 0) continue;
    const t = Math.max(
      0,
      Math.min(
        1,
        ((point[0] - a[0]) * cos * dx + (point[1] - a[1]) * dy) / length,
      ),
    );
    const p: MotionPoint = [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t];
    candidates.push({
      at: distances[i - 1] + t * (distances[i] - distances[i - 1]),
      error: meters(p, point),
    });
  }
  candidates.sort((a, b) => a.error - b.error);
  const nearest = candidates[0];
  if (
    !nearest ||
    nearest.error > 30 ||
    candidates.some(
      (c) => c.error <= nearest.error + 5 && Math.abs(c.at - nearest.at) > 40,
    )
  )
    return null;
  return nearest.at;
}
export function prepareVehicleMotion(
  points: MotionPoint[],
  observation: Observation,
  now: number,
  previous?: Observation,
): VehicleMotion | null {
  if (!previous) return null;
  if (
    !Number.isFinite(observation.timestamp) ||
    !Number.isFinite(now) ||
    !observation.point.every(Number.isFinite) ||
    points.length < 2 ||
    points.some((p) => p.length !== 2 || !p.every(Number.isFinite)) ||
    !previous.point.every(Number.isFinite) ||
    !Number.isFinite(previous.timestamp) ||
    now - previous.timestamp >= 90 ||
    observation.timestamp <= previous.timestamp ||
    observation.timestamp - previous.timestamp > 60 ||
    now < observation.timestamp ||
    now - observation.timestamp >= 90
  )
    return null;
  const distances = [0];
  for (let i = 1; i < points.length; i++)
    distances.push(distances[i - 1] + meters(points[i - 1], points[i]));
  const end = projection(points, distances, observation.point);
  const start = projection(points, distances, previous.point);
  if (end == null || start == null || start > end) return null;
  const duration = observation.timestamp - previous.timestamp;
  const speed = (end - start) / duration;
  if (speed > 55) return null;
  return {
    points,
    distances,
    start,
    end,
    speed,
    timestamp: observation.timestamp,
    receivedAt: now,
    duration,
  };
}
/** Absorb one frontend polling interval; never restart an unfinished segment.
 * Stationary GPS pairs are timed holds, not a reason to jump to the newest point. */
export function queueVehicleMotion(
  plans: VehicleMotion[], next: VehicleMotion, now: number,
): VehicleMotion[] {
  const pending = plans.filter((p) => now - p.timestamp < 90);
  const last = pending.at(-1);
  if (last && next.timestamp <= last.timestamp) return pending;
  const continuous = last && last.points === next.points && Math.abs(last.end - next.start) < 3;
  const receivedAt = continuous
    ? Math.max(now, last.receivedAt + last.duration)
    : now + 10;
  return [...(continuous && pending.length < 8 ? pending : []), { ...next, receivedAt }];
}
export function motionDistance(
  plan: VehicleMotion,
  now: number,
): number | null {
  if (now - plan.timestamp >= 90) return null;
  return Math.min(
    plan.end,
    plan.start + plan.speed * Math.max(0, now - plan.receivedAt),
  );
}
export function motionPoint(
  plan: VehicleMotion,
  distance: number,
): MotionPoint {
  let low = 1,
    high = plan.distances.length - 1;
  while (low < high) {
    const mid = (low + high) >> 1;
    if (plan.distances[mid] < distance) low = mid + 1;
    else high = mid;
  }
  const i = low,
    a = plan.points[i - 1],
    b = plan.points[i],
    span = plan.distances[i] - plan.distances[i - 1];
  const t = span
    ? Math.max(0, Math.min(1, (distance - plan.distances[i - 1]) / span))
    : 0;
  return [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t];
}
