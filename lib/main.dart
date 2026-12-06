import 'dart:math';
import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';

const W = 800.0, H = 400.0, R = 11.0, PR = 22.0;
const pockets = [
  Offset(0, 0), Offset(W / 2, 0), Offset(W, 0),
  Offset(0, H), Offset(W / 2, H), Offset(W, H),
];

class Ball {
  Offset p;
  Offset v = Offset.zero;
  Color c;
  bool out = false;
  Ball(this.p, this.c);
}

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setPreferredOrientations(
      [DeviceOrientation.landscapeLeft, DeviceOrientation.landscapeRight]);
  runApp(const MaterialApp(debugShowCheckedModeBanner: false, home: Game()));
}

class Game extends StatefulWidget {
  const Game({super.key});
  @override
  State<Game> createState() => GameState();
}

class GameState extends State<Game> with SingleTickerProviderStateMixin {
  late List<Ball> balls;
  late final Ticker ticker;
  Duration last = Duration.zero;
  Offset dir = const Offset(1, 0);
  double power = 0.5;

  bool get moving => balls.any((b) => !b.out && b.v != Offset.zero);

  @override
  void initState() {
    super.initState();
    reset();
    ticker = createTicker((e) {
      final dt = ((e - last).inMicroseconds / 1e6).clamp(0.0, 0.033);
      last = e;
      if (moving) {
        for (var i = 0; i < 4; i++) {
          step(dt / 4);
        }
      }
      setState(() {});
    })..start();
  }

  @override
  void dispose() {
    ticker.dispose();
    super.dispose();
  }

  void reset() {
    balls = [Ball(const Offset(200, 200), Colors.white)];
    var k = 0;
    for (var r = 0; r < 5; r++) {
      for (var j = 0; j <= r; j++) {
        balls.add(Ball(
          Offset(550 + r * (R * 1.74 + 0.5), 200 + (j - r / 2) * (2 * R + 0.5)),
          Colors.primaries[k++ % Colors.primaries.length],
        ));
      }
    }
  }

  void step(double dt) {
    for (final b in balls) {
      if (b.out) continue;
      b.p += b.v * dt;
      final sp = b.v.distance;
      if (sp > 0) {
        final ns = sp - 250 * dt;
        b.v = ns < 8 ? Offset.zero : b.v * (ns / sp);
      }
      if (b.p.dx < R) {
        b.p = Offset(R, b.p.dy);
        b.v = Offset(b.v.dx.abs() * 0.9, b.v.dy);
      }
      if (b.p.dx > W - R) {
        b.p = Offset(W - R, b.p.dy);
        b.v = Offset(-b.v.dx.abs() * 0.9, b.v.dy);
      }
      if (b.p.dy < R) {
        b.p = Offset(b.p.dx, R);
        b.v = Offset(b.v.dx, b.v.dy.abs() * 0.9);
      }
      if (b.p.dy > H - R) {
        b.p = Offset(b.p.dx, H - R);
        b.v = Offset(b.v.dx, -b.v.dy.abs() * 0.9);
      }
      for (final k in pockets) {
        if ((b.p - k).distance < PR) {
          b.v = Offset.zero;
          if (identical(b, balls[0])) {
            b.p = const Offset(200, 200);
          } else {
            b.out = true;
          }
          break;
        }
      }
    }
    for (var i = 0; i < balls.length; i++) {
      for (var j = i + 1; j < balls.length; j++) {
        final a = balls[i], c = balls[j];
        if (a.out || c.out) continue;
        final d = c.p - a.p;
        final dist = d.distance;
        if (dist < 2 * R && dist > 0) {
          final n = d / dist;
          final ov = 2 * R - dist;
          a.p -= n * (ov / 2);
          c.p += n * (ov / 2);
          final rel = (a.v.dx - c.v.dx) * n.dx + (a.v.dy - c.v.dy) * n.dy;
          if (rel > 0) {
            a.v -= n * rel;
            c.v += n * rel;
          }
        }
      }
    }
  }

  void aimAt(Offset pos, double s) {
    if (moving) return;
    final d = pos / s - balls[0].p;
    if (d.distance > 5) dir = d / d.distance;
  }

  void shoot() {
    if (moving) return;
    balls[0].v = dir * (power * 1500);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: const Color(0xFF222222),
      body: SafeArea(
        child: Row(children: [
          Expanded(
            child: Center(
              child: AspectRatio(
                aspectRatio: W / H,
                child: LayoutBuilder(builder: (ctx, cons) {
                  final s = cons.maxWidth / W;
                  return GestureDetector(
                    onPanDown: (d) => aimAt(d.localPosition, s),
                    onPanUpdate: (d) => aimAt(d.localPosition, s),
                    child: CustomPaint(
                        size: Size.infinite, painter: TablePainter(this)),
                  );
                }),
              ),
            ),
          ),
          SizedBox(
            width: 90,
            child: Column(children: [
              const SizedBox(height: 8),
              Text('Power ${(power * 100).round()}%',
                  style: const TextStyle(color: Colors.white, fontSize: 12)),
              Expanded(
                child: RotatedBox(
                  quarterTurns: 3,
                  child: Slider(
                      value: power,
                      min: 0.05,
                      max: 1,
                      onChanged: (v) => setState(() => power = v)),
                ),
              ),
              ElevatedButton(onPressed: shoot, child: const Text('SHOOT')),
              TextButton(
                  onPressed: () => setState(reset), child: const Text('Reset')),
            ]),
          ),
        ]),
      ),
    );
  }
}

class TablePainter extends CustomPainter {
  final GameState g;
  TablePainter(this.g);

  @override
  void paint(Canvas canvas, Size size) {
    canvas.scale(size.width / W);
    canvas.drawRect(
        const Rect.fromLTWH(0, 0, W, H), Paint()..color = const Color(0xFF0B6E4F));
    canvas.drawRect(
        const Rect.fromLTWH(0, 0, W, H),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 10
          ..color = const Color(0xFF5B3A1E));
    for (final p in pockets) {
      canvas.drawCircle(p, PR, Paint()..color = Colors.black);
    }
    for (final b in g.balls) {
      if (!b.out) canvas.drawCircle(b.p, R, Paint()..color = b.c);
    }
    if (!g.moving) drawAim(canvas);
  }

  void drawAim(Canvas canvas) {
    final c = g.balls[0].p;
    final d = g.dir;
    var t = double.infinity;
    Ball? hit;
    for (final b in g.balls.skip(1)) {
      if (b.out) continue;
      final f = b.p - c;
      final pr = f.dx * d.dx + f.dy * d.dy;
      if (pr <= 0) continue;
      final pp = f.dx * f.dx + f.dy * f.dy - pr * pr;
      if (pp < 4 * R * R) {
        final tt = pr - sqrt(4 * R * R - pp);
        if (tt < t) {
          t = tt;
          hit = b;
        }
      }
    }
    final inf = double.infinity;
    final tx = d.dx > 0 ? (W - R - c.dx) / d.dx : d.dx < 0 ? (R - c.dx) / d.dx : inf;
    final ty = d.dy > 0 ? (H - R - c.dy) / d.dy : d.dy < 0 ? (R - c.dy) / d.dy : inf;
    final tw = min(tx, ty);
    final white = Paint()
      ..color = Colors.white
      ..strokeWidth = 2;
    final yellow = Paint()
      ..color = Colors.yellow
      ..strokeWidth = 2;
    if (hit != null && t < tw) {
      final e = c + d * t;
      canvas.drawLine(c, e, white);
      canvas.drawCircle(
          e,
          R,
          Paint()
            ..style = PaintingStyle.stroke
            ..color = Colors.white
            ..strokeWidth = 2);
      final n = hit.p - e;
      canvas.drawLine(hit.p, hit.p + n / n.distance * 70, yellow);
    } else {
      final e = c + d * tw;
      canvas.drawLine(c, e, white);
      final bx = tx < ty;
      final r = bx ? Offset(-d.dx, d.dy) : Offset(d.dx, -d.dy);
      canvas.drawLine(e, e + r * 150, yellow);
      final cosv = (bx ? d.dy.abs() : d.dx.abs()).clamp(0.0, 1.0);
      final deg = (acos(cosv) * 180 / pi).round();
      final tp = TextPainter(
        text: TextSpan(
            text: '$deg°',
            style: const TextStyle(color: Colors.yellow, fontSize: 16)),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, e + const Offset(8, 8));
    }
  }

  @override
  bool shouldRepaint(covariant CustomPainter old) => true;
}
