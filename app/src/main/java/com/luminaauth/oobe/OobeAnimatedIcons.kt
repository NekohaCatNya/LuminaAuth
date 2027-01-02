package com.luminaauth.oobe

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser

// ————————————————————————————————————————————————————————————
// OOBE 第二/三页顶部动图：Compose Canvas 自绘版本
// 原先由 HyperOS OOBE 提取的 password.json / basic_settings.json（Lottie）播放，
// 现已按关键帧时间轴改写为 Compose Path + Canvas + Animatable，不再依赖 Lottie。
// ————————————————————————————————————————————————————————————

private val OobeIconBlue = Color(0xFF3482FF)
private const val ICON_CANVAS = 140f

// —— 齿轮（basic_settings）——
private const val GEAR_TOTAL_FRAMES = 94f
private const val GEAR_TOTAL_MILLIS = 1567

// 原 Lottie：opacity 12→21 帧；rotation 18→78 帧，-120°→0°
private val GearFadeEase = CubicBezierEasing(0.167f, 0.167f, 0.833f, 0.833f)
private val GearSpinEase = CubicBezierEasing(0.349f, 0.112f, 0.25f, 1f)

/** 8 齿外轮廓 + 3 个镂空扇叶 + 中心圆孔，按 even-odd 填充组合成齿轮。 */
private const val GEAR_PATH_DATA = "M 57.28 131.08 C 58.27 131.28 58.77 131.39 59.28 131.29 C 59.7 131.21 60.15 131 60.48 130.72 C 60.87 130.39 61.12 129.91 61.62 128.96 C 61.62 128.96 64.25 123.92 64.25 123.92 C 64.72 123.03 64.95 122.59 65.27 122.29 C 65.57 122.01 65.88 121.83 66.27 121.7 C 66.69 121.57 67.23 121.59 68.31 121.62 C 68.89 121.64 69.47 121.65 70.05 121.65 C 70.63 121.65 71.21 121.64 71.79 121.62 C 72.87 121.59 73.41 121.57 73.83 121.7 C 74.22 121.82 74.53 122.01 74.83 122.29 C 75.15 122.59 75.39 123.03 75.85 123.92 C 75.85 123.92 78.48 128.96 78.48 128.96 C 78.98 129.92 79.23 130.4 79.62 130.73 C 79.95 131.01 80.4 131.22 80.83 131.3 C 81.33 131.39 81.83 131.29 82.82 131.08 C 82.93 131.06 83.04 131.03 83.15 131.01 C 84.15 130.8 84.64 130.69 85.06 130.4 C 85.42 130.15 85.75 129.78 85.94 129.39 C 86.16 128.93 86.19 128.39 86.26 127.31 C 86.26 127.31 86.62 121.65 86.62 121.65 C 86.68 120.65 86.71 120.15 86.88 119.74 C 87.04 119.36 87.25 119.07 87.56 118.8 C 87.89 118.51 88.39 118.3 89.4 117.89 C 90.47 117.46 91.53 116.99 92.57 116.48 C 93.54 116.01 94.03 115.77 94.47 115.72 C 94.88 115.67 95.24 115.71 95.62 115.84 C 96.04 115.99 96.44 116.3 97.22 116.93 C 97.22 116.93 101.66 120.45 101.66 120.45 C 102.51 121.12 102.93 121.45 103.42 121.6 C 103.84 121.72 104.34 121.73 104.76 121.63 C 105.26 121.51 105.67 121.21 106.49 120.61 C 106.58 120.55 106.68 120.48 106.77 120.41 C 107.59 119.81 108 119.52 108.26 119.08 C 108.49 118.71 108.63 118.23 108.65 117.8 C 108.66 117.29 108.47 116.78 108.1 115.77 C 108.1 115.77 106.12 110.45 106.12 110.45 C 105.77 109.51 105.59 109.04 105.59 108.6 C 105.58 108.19 105.65 107.84 105.82 107.46 C 106 107.06 106.38 106.67 107.13 105.89 C 107.94 105.06 108.71 104.2 109.46 103.31 C 110.16 102.48 110.5 102.07 110.89 101.85 C 111.24 101.64 111.58 101.53 111.99 101.49 C 112.43 101.46 112.92 101.58 113.89 101.83 C 113.89 101.83 119.39 103.25 119.39 103.25 C 120.43 103.51 120.95 103.65 121.46 103.58 C 121.89 103.52 122.35 103.33 122.69 103.06 C 123.1 102.75 123.36 102.31 123.87 101.44 C 123.92 101.34 123.98 101.24 124.03 101.15 C 124.54 100.27 124.79 99.83 124.86 99.32 C 124.92 98.89 124.86 98.4 124.69 97.99 C 124.5 97.52 124.12 97.13 123.37 96.36 C 123.37 96.36 119.41 92.32 119.41 92.32 C 118.7 91.6 118.35 91.24 118.16 90.84 C 117.99 90.47 117.91 90.12 117.92 89.71 C 117.92 89.26 118.11 88.75 118.48 87.74 C 118.87 86.65 119.23 85.54 119.56 84.42 C 119.86 83.38 120.01 82.86 120.26 82.5 C 120.5 82.16 120.77 81.92 121.13 81.72 C 121.52 81.51 122.01 81.42 123 81.26 C 123 81.26 128.57 80.32 128.57 80.32 C 129.64 80.14 130.17 80.05 130.61 79.78 C 130.98 79.55 131.31 79.19 131.52 78.8 C 131.77 78.35 131.82 77.85 131.93 76.84 C 131.94 76.73 131.95 76.61 131.96 76.5 C 132.06 75.49 132.12 74.99 131.97 74.5 C 131.85 74.08 131.59 73.66 131.28 73.36 C 130.91 73 130.41 72.8 129.41 72.41 C 129.41 72.41 124.15 70.33 124.15 70.33 C 123.21 69.96 122.75 69.78 122.41 69.49 C 122.1 69.22 121.89 68.92 121.72 68.55 C 121.55 68.14 121.51 67.6 121.44 66.52 C 121.36 65.35 121.23 64.19 121.08 63.04 C 120.93 61.97 120.86 61.43 120.94 61 C 121.03 60.6 121.17 60.27 121.42 59.94 C 121.69 59.59 122.1 59.31 122.94 58.76 C 122.94 58.76 127.65 55.63 127.65 55.63 C 128.55 55.03 129 54.74 129.29 54.31 C 129.53 53.95 129.69 53.49 129.73 53.05 C 129.77 52.54 129.61 52.06 129.3 51.09 C 129.27 50.99 129.23 50.88 129.2 50.77 C 128.88 49.81 128.73 49.33 128.39 48.94 C 128.11 48.61 127.71 48.33 127.3 48.18 C 126.81 48 126.27 48.03 125.2 48.07 C 125.2 48.07 119.56 48.31 119.56 48.31 C 118.56 48.35 118.06 48.37 117.63 48.25 C 117.24 48.13 116.93 47.95 116.62 47.67 C 116.3 47.37 116.04 46.89 115.53 45.94 C 114.98 44.9 114.4 43.89 113.78 42.9 C 113.21 41.98 112.92 41.52 112.82 41.09 C 112.73 40.68 112.73 40.32 112.83 39.92 C 112.93 39.49 113.2 39.07 113.73 38.22 C 113.73 38.22 116.75 33.48 116.75 33.48 C 117.33 32.57 117.62 32.11 117.71 31.6 C 117.78 31.17 117.74 30.68 117.6 30.27 C 117.43 29.79 117.09 29.41 116.41 28.66 C 116.33 28.57 116.26 28.48 116.18 28.4 C 115.5 27.65 115.16 27.27 114.7 27.05 C 114.3 26.86 113.82 26.77 113.38 26.81 C 112.87 26.84 112.39 27.08 111.42 27.56 C 111.42 27.56 106.39 30.06 106.39 30.06 C 105.5 30.51 105.04 30.73 104.6 30.79 C 104.2 30.84 103.84 30.8 103.45 30.67 C 103.03 30.53 102.6 30.19 101.75 29.53 C 100.82 28.81 99.87 28.11 98.9 27.45 C 98.01 26.85 97.56 26.55 97.3 26.19 C 97.05 25.86 96.91 25.53 96.83 25.13 C 96.74 24.69 96.82 24.2 96.96 23.21 C 96.96 23.21 97.79 17.64 97.79 17.64 C 97.95 16.58 98.03 16.04 97.9 15.55 C 97.8 15.12 97.56 14.69 97.26 14.37 C 96.91 14 96.45 13.79 95.52 13.38 C 95.42 13.33 95.31 13.29 95.21 13.24 C 94.29 12.83 93.82 12.63 93.31 12.61 C 92.87 12.6 92.39 12.71 92.01 12.92 C 91.56 13.16 91.21 13.58 90.53 14.41 C 90.53 14.41 86.95 18.73 86.95 18.73 C 86.31 19.51 85.99 19.89 85.61 20.12 C 85.26 20.33 84.92 20.45 84.51 20.48 C 84.07 20.53 83.54 20.39 82.49 20.13 C 81.36 19.85 80.21 19.61 79.04 19.4 C 77.97 19.21 77.44 19.12 77.05 18.9 C 76.69 18.7 76.43 18.46 76.19 18.12 C 75.94 17.76 75.8 17.28 75.53 16.31 C 75.53 16.31 74.03 10.92 74.03 10.92 C 73.74 9.88 73.6 9.36 73.28 8.96 C 73.01 8.61 72.62 8.31 72.22 8.15 C 71.75 7.95 71.24 7.95 70.22 7.95 C 70.22 7.95 70.06 7.95 70.06 7.95 C 70.06 7.95 69.88 7.95 69.88 7.95 C 68.86 7.95 68.35 7.95 67.88 8.15 C 67.48 8.32 67.09 8.61 66.82 8.96 C 66.5 9.36 66.36 9.88 66.07 10.92 C 66.07 10.92 64.57 16.31 64.57 16.31 C 64.3 17.27 64.16 17.76 63.91 18.12 C 63.67 18.46 63.41 18.7 63.05 18.9 C 62.66 19.12 62.13 19.21 61.06 19.4 C 59.89 19.61 58.74 19.85 57.61 20.13 C 56.56 20.39 56.03 20.52 55.59 20.48 C 55.18 20.44 54.84 20.33 54.49 20.12 C 54.11 19.89 53.79 19.5 53.15 18.73 C 53.15 18.73 49.58 14.42 49.58 14.42 C 48.9 13.58 48.55 13.17 48.1 12.93 C 47.71 12.72 47.23 12.61 46.8 12.62 C 46.28 12.63 45.82 12.84 44.89 13.25 C 44.79 13.3 44.68 13.34 44.58 13.39 C 43.65 13.81 43.19 14.01 42.84 14.38 C 42.54 14.7 42.3 15.13 42.2 15.56 C 42.08 16.05 42.16 16.59 42.31 17.65 C 42.31 17.65 43.14 23.2 43.14 23.2 C 43.28 24.19 43.36 24.69 43.27 25.12 C 43.19 25.53 43.05 25.85 42.81 26.18 C 42.54 26.54 42.09 26.84 41.2 27.45 C 40.22 28.11 39.27 28.8 38.35 29.52 C 37.49 30.19 37.07 30.52 36.65 30.67 C 36.26 30.8 35.9 30.83 35.49 30.78 C 35.05 30.73 34.6 30.5 33.7 30.06 C 33.7 30.06 28.69 27.57 28.69 27.57 C 27.73 27.09 27.25 26.85 26.73 26.81 C 26.3 26.78 25.82 26.87 25.42 27.06 C 24.96 27.28 24.62 27.66 23.94 28.41 C 23.86 28.5 23.78 28.58 23.7 28.67 C 23.02 29.43 22.69 29.8 22.51 30.29 C 22.37 30.7 22.33 31.19 22.4 31.62 C 22.49 32.13 22.78 32.58 23.36 33.49 C 23.36 33.49 26.36 38.21 26.36 38.21 C 26.9 39.06 27.17 39.48 27.27 39.92 C 27.36 40.32 27.36 40.68 27.27 41.08 C 27.18 41.51 26.89 41.97 26.32 42.89 C 25.7 43.88 25.11 44.9 24.56 45.94 C 24.05 46.89 23.79 47.37 23.47 47.67 C 23.16 47.95 22.85 48.13 22.46 48.25 C 22.03 48.37 21.53 48.35 20.53 48.31 C 20.53 48.31 14.93 48.07 14.93 48.07 C 13.85 48.03 13.31 48.01 12.83 48.18 C 12.42 48.33 12.01 48.61 11.73 48.94 C 11.4 49.33 11.24 49.81 10.92 50.77 C 10.89 50.88 10.85 51 10.82 51.11 C 10.51 52.07 10.35 52.55 10.39 53.06 C 10.43 53.5 10.59 53.97 10.83 54.33 C 11.12 54.75 11.57 55.05 12.47 55.64 C 12.47 55.64 17.15 58.75 17.15 58.75 C 17.99 59.31 18.4 59.59 18.67 59.94 C 18.92 60.27 19.07 60.59 19.15 60.99 C 19.24 61.43 19.16 61.96 19.02 63.03 C 18.86 64.18 18.74 65.35 18.65 66.52 C 18.58 67.6 18.54 68.14 18.37 68.55 C 18.2 68.93 17.99 69.22 17.68 69.49 C 17.34 69.78 16.88 69.96 15.94 70.33 C 15.94 70.33 10.72 72.4 10.72 72.4 C 9.72 72.8 9.22 72.99 8.85 73.35 C 8.53 73.65 8.28 74.07 8.15 74.49 C 8.01 74.98 8.06 75.48 8.16 76.49 C 8.17 76.61 8.18 76.73 8.2 76.84 C 8.3 77.85 8.36 78.36 8.6 78.81 C 8.81 79.19 9.15 79.55 9.52 79.78 C 9.95 80.05 10.49 80.14 11.55 80.32 C 11.55 80.32 17.09 81.26 17.09 81.26 C 18.08 81.42 18.57 81.51 18.96 81.72 C 19.32 81.92 19.59 82.16 19.83 82.49 C 20.08 82.86 20.23 83.38 20.53 84.42 C 20.86 85.54 21.22 86.65 21.62 87.74 C 21.99 88.76 22.17 89.27 22.18 89.71 C 22.18 90.13 22.1 90.48 21.93 90.85 C 21.74 91.25 21.39 91.61 20.69 92.33 C 20.69 92.33 16.75 96.34 16.75 96.34 C 15.99 97.11 15.62 97.5 15.42 97.98 C 15.26 98.38 15.2 98.87 15.25 99.3 C 15.32 99.81 15.57 100.25 16.08 101.13 C 16.14 101.23 16.2 101.33 16.26 101.43 C 16.77 102.31 17.02 102.75 17.43 103.06 C 17.77 103.32 18.23 103.51 18.66 103.57 C 19.17 103.64 19.69 103.51 20.73 103.24 C 20.73 103.24 26.21 101.83 26.21 101.83 C 27.18 101.58 27.66 101.46 28.1 101.5 C 28.51 101.53 28.85 101.64 29.21 101.85 C 29.59 102.07 29.94 102.49 30.63 103.31 C 31.38 104.2 32.16 105.06 32.96 105.9 C 33.71 106.68 34.09 107.07 34.28 107.47 C 34.45 107.84 34.52 108.19 34.51 108.61 C 34.5 109.05 34.33 109.52 33.98 110.46 C 33.98 110.46 32.01 115.76 32.01 115.76 C 31.63 116.77 31.44 117.27 31.46 117.78 C 31.47 118.22 31.61 118.69 31.84 119.06 C 32.11 119.5 32.52 119.8 33.34 120.4 C 33.43 120.47 33.52 120.54 33.62 120.6 C 34.44 121.2 34.85 121.5 35.35 121.62 C 35.77 121.72 36.27 121.71 36.69 121.59 C 37.18 121.45 37.6 121.11 38.45 120.44 C 38.45 120.44 42.87 116.93 42.87 116.93 C 43.66 116.3 44.05 115.99 44.47 115.85 C 44.86 115.71 45.22 115.67 45.63 115.72 C 46.07 115.77 46.55 116.01 47.53 116.48 C 48.57 116.99 49.63 117.46 50.7 117.9 C 51.71 118.3 52.21 118.51 52.54 118.8 C 52.85 119.07 53.06 119.37 53.22 119.74 C 53.39 120.15 53.42 120.65 53.49 121.65 C 53.49 121.65 53.84 127.31 53.84 127.31 C 53.91 128.38 53.94 128.92 54.16 129.38 C 54.35 129.77 54.68 130.15 55.04 130.39 C 55.46 130.68 55.96 130.79 56.95 131 C 57.06 131.03 57.17 131.05 57.28 131.08 Z M 77.72 28.85 C 78.92 28.51 79.97 28.82 82.08 29.43 C 85.25 30.34 88.35 31.65 91.33 33.37 C 107.69 42.81 115.17 61.72 110.86 79.18 C 110.33 81.31 110.07 82.38 109.17 83.25 C 108.47 83.93 107.24 84.46 106.26 84.49 C 105.01 84.53 103.89 83.88 101.65 82.59 C 101.65 82.59 83.81 72.29 83.81 72.29 C 83.02 71.84 82.62 70.93 82.68 70.01 C 82.96 65.58 80.77 61.16 76.66 58.79 C 76.42 58.65 76.18 58.52 75.94 58.41 C 75.12 58 74.53 57.2 74.53 56.28 C 74.53 56.28 74.53 35.69 74.53 35.69 C 74.53 33.11 74.53 31.82 75.19 30.76 C 75.7 29.92 76.78 29.12 77.72 28.85 Z M 62.39 28.86 C 63.33 29.12 64.41 29.93 64.93 30.76 C 65.59 31.82 65.58 33.11 65.58 35.69 C 65.58 35.69 65.58 56.28 65.58 56.28 C 65.58 57.2 64.99 58 64.17 58.41 C 63.93 58.52 63.69 58.65 63.45 58.79 C 59.34 61.16 57.15 65.58 57.43 70.02 C 57.49 70.93 57.09 71.84 56.3 72.3 C 56.3 72.3 38.46 82.59 38.46 82.59 C 36.22 83.89 35.1 84.53 33.86 84.49 C 32.88 84.46 31.64 83.94 30.94 83.25 C 30.05 82.38 29.78 81.31 29.26 79.18 C 24.95 61.72 32.46 42.81 48.81 33.37 C 51.79 31.65 54.88 30.35 58.03 29.43 C 60.14 28.82 61.19 28.52 62.39 28.86 Z M 98.8 100.02 C 96.43 102.3 93.74 104.34 90.76 106.06 C 74.41 115.5 54.29 112.53 41.33 100.06 C 39.74 98.54 38.95 97.78 38.64 96.57 C 38.4 95.62 38.56 94.29 39.03 93.42 C 39.62 92.32 40.74 91.67 42.97 90.38 C 42.97 90.38 60.81 80.08 60.81 80.08 C 61.6 79.63 62.59 79.74 63.35 80.24 C 67.05 82.7 71.98 83.01 76.09 80.64 C 76.32 80.51 76.55 80.36 76.77 80.21 C 77.54 79.7 78.53 79.59 79.32 80.05 C 79.32 80.05 97.15 90.34 97.15 90.34 C 99.39 91.63 100.51 92.28 101.09 93.38 C 101.56 94.24 101.72 95.58 101.48 96.53 C 101.17 97.74 100.38 98.5 98.8 100.02 Z M 70.06 73.48 C 67.83 73.48 66.03 71.67 66.03 69.45 C 66.03 67.22 67.83 65.42 70.06 65.42 C 72.28 65.42 74.08 67.22 74.08 69.45 C 74.08 71.67 72.28 73.48 70.06 73.48 Z"

// —— 小锁（password）——
private const val LOCK_TOTAL_FRAMES = 90f
private const val LOCK_TOTAL_MILLIS = 1500
/** 原 Lottie 顶层预合成层从第 12 帧开始（ip = st = 12），内部图层关键帧相对预合成时间轴。 */
private const val LOCK_PRECOMP_START_FRAMES = 12f

private val LockFadeEase = CubicBezierEasing(0.167f, 0.167f, 0.833f, 0.833f)
private val LockSlideEase = CubicBezierEasing(0.25f, 0.084f, 0.25f, 1f)
private val LockDropEase = CubicBezierEasing(0.297f, 0.843f, 0.573f, 1f)
private val LockBounceEase = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
private val ShackleSlideEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
private val ShackleCloseEase = CubicBezierEasing(0.42f, 0f, 0.999f, 1f)
private val ShackleSpringEase = CubicBezierEasing(0.167f, 0f, 0.999f, 1f)

/** 锁体外框（圆角矩形环，even-odd 挖空）。 */
private const val LOCK_BODY_PATH_DATA = "M -48.62 -11.69 C -48.62 -21.64 -48.62 -26.61 -46.69 -30.41 C -44.98 -33.76 -42.26 -36.48 -38.92 -38.18 C -35.12 -40.12 -30.14 -40.12 -20.19 -40.12 C -20.19 -40.12 20.19 -40.12 20.19 -40.12 C 30.14 -40.12 35.12 -40.12 38.92 -38.18 C 42.26 -36.48 44.98 -33.76 46.69 -30.41 C 48.62 -26.61 48.62 -21.64 48.62 -11.69 C 48.62 -11.69 48.62 11.69 48.62 11.69 C 48.62 21.64 48.62 26.61 46.69 30.41 C 44.98 33.76 42.26 36.48 38.92 38.18 C 35.12 40.12 30.14 40.12 20.19 40.12 C 20.19 40.12 -20.19 40.12 -20.19 40.12 C -30.14 40.12 -35.12 40.12 -38.92 38.18 C -42.26 36.48 -44.98 33.76 -46.69 30.41 C -48.62 26.61 -48.62 21.64 -48.62 11.69 C -48.62 11.69 -48.62 -11.69 -48.62 -11.69 Z M -38.93 -15.78 C -38.93 -15.78 -38.93 15.77 -38.93 15.77 C -38.93 20.9 -38.93 23.46 -37.93 25.42 C -37.06 27.14 -35.66 28.54 -33.93 29.42 C -31.98 30.42 -29.41 30.42 -24.29 30.42 C -24.29 30.42 24.28 30.42 24.28 30.42 C 29.41 30.42 31.97 30.42 33.93 29.42 C 35.65 28.54 37.05 27.14 37.93 25.42 C 38.93 23.46 38.93 20.9 38.93 15.77 C 38.93 15.77 38.93 -15.78 38.93 -15.78 C 38.93 -20.91 38.93 -23.47 37.93 -25.43 C 37.05 -27.15 35.65 -28.55 33.93 -29.43 C 31.97 -30.43 29.41 -30.43 24.28 -30.43 C 24.28 -30.43 -24.29 -30.43 -24.29 -30.43 C -29.41 -30.43 -31.98 -30.43 -33.93 -29.43 C -35.66 -28.55 -37.06 -27.15 -37.93 -25.43 C -38.93 -23.47 -38.93 -20.91 -38.93 -15.78 Z"

/** 锁芯：上方圆点 + 下方钥匙孔，非零环绕相互叠加。 */
private const val LOCK_KEYHOLE_PATH_DATA = "M 0.01 -1.23 C 4.73 -1.23 8.56 -5.06 8.56 -9.78 C 8.56 -14.51 4.73 -18.34 0.01 -18.34 C -4.72 -18.34 -8.55 -14.51 -8.55 -9.78 C -8.55 -5.06 -4.72 -1.23 0.01 -1.23 Z M -1.84 -6.89 C -3.5 -6.89 -4.85 -5.54 -4.85 -3.87 C -4.85 -3.87 -4.85 13.23 -4.85 13.23 C -4.85 14.9 -3.5 16.25 -1.84 16.25 C -1.84 16.25 1.83 16.25 1.83 16.25 C 3.49 16.25 4.84 14.9 4.84 13.23 C 4.84 13.23 4.84 -3.87 4.84 -3.87 C 4.84 -5.54 3.49 -6.89 1.83 -6.89 C 1.83 -6.89 -1.84 -6.89 -1.84 -6.89 Z"

private class ShackleShape(
    val v: FloatArray,
    val i: FloatArray,
    val o: FloatArray,
)

// 锁梁关键帧（局部坐标，相对父层位置；来自原 Lottie 的 5 个关键形状）
private val ShackleSliding = ShackleShape(
    v = floatArrayOf(-77.44f, -50.79f, -77.3f, -59.11f, -51.72f, -85.29f, -26.14f, -59.11f, -26.24f, -36.29f),
    i = floatArrayOf(0f, 0f, 0f, 0f, -14.13f, 0f, 0f, -14.46f, 0f, 0f),
    o = floatArrayOf(0f, 0f, 0f, -14.46f, 14.13f, 0f, 0f, 0f, 0f, 0f),
)
private val ShackleOpen = ShackleShape(
    v = floatArrayOf(26.35f, -50.79f, 26.21f, -59.11f, 0.04f, -85.29f, -26.14f, -59.11f, -26.04f, -36.29f),
    i = floatArrayOf(0f, 0f, 0f, 0f, 14.46f, 0f, 0f, -14.46f, 0f, 0f),
    o = floatArrayOf(0f, 0f, 0f, -14.46f, -14.46f, 0f, 0f, 0f, 0f, 0f),
)
private val ShackleClosing = ShackleShape(
    v = floatArrayOf(26.39f, -39.79f, 26.16f, -51.11f, -0.02f, -77.29f, -26.19f, -51.11f, -26.07f, -39.29f),
    i = floatArrayOf(0f, 0f, 0f, 0f, 14.46f, 0f, 0f, -14.46f, 0f, 0f),
    o = floatArrayOf(0f, 0f, 0f, -14.46f, -14.46f, 0f, 0f, 0f, 0f, 0f),
)
private val ShackleClosed = ShackleShape(
    v = floatArrayOf(26.43f, -40.29f, 26.23f, -53.11f, 0.05f, -79.29f, -26.12f, -53.11f, -26.04f, -36.29f),
    i = floatArrayOf(0f, 0f, 0f, 0f, 14.46f, 0f, 0f, -14.46f, 0f, 0f),
    o = floatArrayOf(0f, 0f, 0f, -14.46f, -14.46f, 0f, 0f, 0f, 0f, 0f),
)

/**
 * OOBE 第三页「基础设置」页头的齿轮图标。
 *
 * 对应原 `basic_settings.json`：淡入 200–350ms；-120° 旋转到 0° 发生在 300–1300ms，
 * 之后停在最终帧。整体画布 140×140，图标按 [Modifier] 尺寸等比缩放。
 */
@Composable
internal fun OobeGearIcon(modifier: Modifier = Modifier) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = GEAR_TOTAL_MILLIS, easing = LinearEasing),
        )
    }
    val gearPath = remember {
        PathParser().parsePathString(GEAR_PATH_DATA).toPath().apply {
            fillType = PathFillType.EvenOdd
        }
    }

    Canvas(modifier = modifier) {
        val frame = progress.value * GEAR_TOTAL_FRAMES
        val alpha = gearAlphaAt(frame)
        if (alpha <= 0f) return@Canvas
        val rotation = gearRotationAt(frame)

        val iconScale = size.minDimension / ICON_CANVAS
        val offsetX = (size.width - ICON_CANVAS * iconScale) * 0.5f
        val offsetY = (size.height - ICON_CANVAS * iconScale) * 0.5f
        withTransform({
            translate(left = offsetX, top = offsetY)
            scale(scaleX = iconScale, scaleY = iconScale, pivot = Offset.Zero)
        }) {
            rotate(degrees = rotation, pivot = Offset(70f, 70f)) {
                drawPath(path = gearPath, color = OobeIconBlue, alpha = alpha)
            }
        }
    }
}

private fun gearAlphaAt(frame: Float): Float = when {
    frame <= 12f -> 0f
    frame >= 21f -> 1f
    else -> GearFadeEase.transform((frame - 12f) / 9f)
}

private fun gearRotationAt(frame: Float): Float = when {
    frame <= 18f -> -120f
    frame >= 78f -> 0f
    else -> -120f + 120f * GearSpinEase.transform((frame - 18f) / 60f)
}

/**
 * OOBE 第二页「权限设置」顶部的小锁图标。
 *
 * 对应原 `password.json` 的 1.5s 单次动画（顶层预合成从第 12 帧开始，内部位移动画
 * 整体延后 0.2s）：
 * - 0.20–0.35s 在右侧起始位置淡入；
 * - 0.30–0.66s 锁体从右侧滑入并落定（x 85→70），同时锁梁从左侧滑到锁体上方；
 * - 0.66–0.75s 停顿，0.75–0.95s 锁体下压回弹、锁梁向下扣合并回弹，最终停在闭合状态。
 */
@Composable
internal fun OobeLockIcon(modifier: Modifier = Modifier) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = LOCK_TOTAL_MILLIS, easing = LinearEasing),
        )
    }
    val bodyPath = remember {
        PathParser().parsePathString(LOCK_BODY_PATH_DATA).toPath().apply {
            fillType = PathFillType.EvenOdd
        }
    }
    val keyholePath = remember {
        PathParser().parsePathString(LOCK_KEYHOLE_PATH_DATA).toPath()
    }
    val shacklePath = remember { Path() }

    Canvas(modifier = modifier) {
        val frame = progress.value * LOCK_TOTAL_FRAMES
        val alpha = lockAlphaAt(frame)
        if (alpha <= 0f) return@Canvas
        // 原 Lottie 的位移与锁梁关键帧在预合成内部时间轴：先减掉顶层 12 帧起点偏移，
        // 否则开头的淡入 / 右侧滑入前半段会被跳过，动画看起来直接从中间开始。
        val innerFrame = (frame - LOCK_PRECOMP_START_FRAMES).coerceAtLeast(0f)
        val lockPosition = lockPositionAt(innerFrame)

        val iconScale = size.minDimension / ICON_CANVAS
        val offsetX = (size.width - ICON_CANVAS * iconScale) * 0.5f
        val offsetY = (size.height - ICON_CANVAS * iconScale) * 0.5f
        withTransform({
            translate(left = offsetX, top = offsetY)
            scale(scaleX = iconScale, scaleY = iconScale, pivot = Offset.Zero)
        }) {
            translate(left = lockPosition.x, top = lockPosition.y) {
                drawPath(path = bodyPath, color = OobeIconBlue, alpha = alpha)
                drawPath(path = keyholePath, color = OobeIconBlue, alpha = alpha)
                buildShacklePath(shacklePath, innerFrame)
                drawPath(
                    path = shacklePath,
                    color = OobeIconBlue,
                    alpha = alpha,
                    style = Stroke(
                        width = 10f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
}

private fun lockAlphaAt(frame: Float): Float = when {
    frame <= 12f -> 0f
    frame >= 21f -> 1f
    else -> LockFadeEase.transform((frame - 12f) / 9f)
}

private fun lockPositionAt(frame: Float): Offset = when {
    frame <= 6f -> Offset(84.998f, 91.25f)
    frame < 27.834f -> {
        val t = LockSlideEase.transform((frame - 6f) / (27.834f - 6f))
        Offset(
            x = lerp(84.998f, 70f, t),
            y = lerp(91.25f, 92.442f, t),
        )
    }
    frame <= 33.168f -> Offset(70f, 92.442f)
    frame < 38.584f -> {
        val t = LockDropEase.transform((frame - 33.168f) / (38.584f - 33.168f))
        Offset(
            x = lerp(70f, 69.998f, t),
            y = lerp(92.442f, 94.25f, t),
        )
    }
    frame < 45.084f -> {
        val t = LockBounceEase.transform((frame - 38.584f) / (45.084f - 38.584f))
        Offset(
            x = lerp(69.998f, 69.998f, t),
            y = lerp(94.25f, 91.25f, t),
        )
    }
    else -> Offset(69.998f, 91.25f)
}

private fun buildShacklePath(path: Path, frame: Float) {
    val from: ShackleShape
    val to: ShackleShape
    val fraction: Float
    when {
        frame <= 6f -> {
            from = ShackleSliding
            to = ShackleSliding
            fraction = 0f
        }
        frame < 27.834f -> {
            from = ShackleSliding
            to = ShackleOpen
            fraction = ShackleSlideEase.transform((frame - 6f) / (27.834f - 6f))
        }
        frame < 28.834f -> {
            from = ShackleOpen
            to = ShackleOpen
            fraction = 0f
        }
        frame < 34.25f -> {
            from = ShackleOpen
            to = ShackleClosing
            fraction = ShackleCloseEase.transform((frame - 28.834f) / (34.25f - 28.834f))
        }
        frame < 44f -> {
            from = ShackleClosing
            to = ShackleClosed
            fraction = ShackleSpringEase.transform((frame - 34.25f) / (44f - 34.25f))
        }
        else -> {
            from = ShackleClosed
            to = ShackleClosed
            fraction = 0f
        }
    }

    path.reset()
    for (index in 0 until 4) {
        val next = index + 1
        val vx0 = lerp(from.v[index * 2], to.v[index * 2], fraction)
        val vy0 = lerp(from.v[index * 2 + 1], to.v[index * 2 + 1], fraction)
        val vx1 = lerp(from.v[next * 2], to.v[next * 2], fraction)
        val vy1 = lerp(from.v[next * 2 + 1], to.v[next * 2 + 1], fraction)
        val c1x = vx0 + lerp(from.o[index * 2], to.o[index * 2], fraction)
        val c1y = vy0 + lerp(from.o[index * 2 + 1], to.o[index * 2 + 1], fraction)
        val c2x = vx1 + lerp(from.i[next * 2], to.i[next * 2], fraction)
        val c2y = vy1 + lerp(from.i[next * 2 + 1], to.i[next * 2 + 1], fraction)
        if (index == 0) path.moveTo(vx0, vy0)
        path.cubicTo(c1x, c1y, c2x, c2y, vx1, vy1)
    }
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
