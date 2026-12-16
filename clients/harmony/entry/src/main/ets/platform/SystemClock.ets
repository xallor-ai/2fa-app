import { Clock } from './Ports';

export class SystemClock implements Clock {
  epochSeconds(): number {
    return Math.floor(Date.now() / 1000);
  }
}
