FROM node:22-bookworm-slim AS ui
WORKDIR /ui
COPY --from=frontend package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-fund --no-audit
COPY --from=frontend . .
ARG VITE_PREVIEW_AUTO_REFRESH=false
RUN npm run build

FROM maven:3.9.9-eclipse-temurin-21 AS deps
WORKDIR /work
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q test-compile
FROM deps AS build
COPY . .
COPY --from=ui /ui/dist/ src/main/resources/static/
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache curl
COPY --from=build /work/target/procurement.jar /app.jar
USER 10001
ENTRYPOINT ["java","-jar","/app.jar"]
