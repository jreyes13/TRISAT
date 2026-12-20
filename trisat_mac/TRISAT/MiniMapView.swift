import SwiftUI
import MapKit

struct MiniMapView: View {
    let coordinate: CLLocationCoordinate2D?
    var height: CGFloat = 160

    @State private var position: MapCameraPosition = .automatic

    private static let span = MKCoordinateSpan(latitudeDelta: 0.008, longitudeDelta: 0.008)

    private func center(on coord: CLLocationCoordinate2D) {
        position = .region(MKCoordinateRegion(center: coord, span: Self.span))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "map.fill")
                    .foregroundColor(.cyan)
                Text("Geospatial Position Map")
                    .font(.caption)
                    .fontWeight(.bold)
                    .foregroundColor(.secondary)
                Spacer()
                if coordinate != nil {
                    Text("LIVE FIX")
                        .font(.caption2)
                        .fontWeight(.bold)
                        .foregroundColor(.green)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.green.opacity(0.15))
                        .cornerRadius(4)
                } else {
                    Text("NO FIX")
                        .font(.caption2)
                        .fontWeight(.bold)
                        .foregroundColor(.orange)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.orange.opacity(0.15))
                        .cornerRadius(4)
                }
            }

            if let coord = coordinate {
                Map(position: $position) {
                    Marker("Position", coordinate: coord)
                        .tint(.cyan)
                }
                .frame(height: height)
                .cornerRadius(12)
                .onAppear { center(on: coord) }
                // Follow both coordinates (the old code only reacted to latitude changes).
                .onChange(of: coord.latitude) { center(on: coord) }
                .onChange(of: coord.longitude) { center(on: coord) }
            } else {
                ZStack {
                    RoundedRectangle(cornerRadius: 12)
                        .fill(Color.black.opacity(0.25))
                        .frame(height: height)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12)
                                .strokeBorder(Color.orange.opacity(0.3), style: StrokeStyle(lineWidth: 1, dash: [6]))
                        )

                    VStack(spacing: 8) {
                        Image(systemName: "location.slash.fill")
                            .font(.system(size: 26))
                            .foregroundColor(.orange)

                        Text("Waiting for Location Fix...")
                            .font(.subheadline)
                            .fontWeight(.bold)
                            .foregroundColor(.primary)

                        Text("Position is required to project celestial orbits.\nEnable Location Services in macOS Settings or link a GNSS receiver.")
                            .font(.caption2)
                            .multilineTextAlignment(.center)
                            .foregroundColor(.secondary)
                            .padding(.horizontal, 16)
                    }
                }
            }
        }
        .padding(12)
        .background(Color.gray.opacity(0.1))
        .cornerRadius(14)
    }
}
