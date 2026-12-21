# 前端镜像：Node 构建静态资源 → Nginx 托管并反代 /agent-api 到主工程容器
FROM node:20-alpine AS build
WORKDIR /app
# 可选：网络受限时可传 --build-arg NPM_REGISTRY=https://registry.npmmirror.com 覆盖 npm 源
ARG NPM_REGISTRY=
COPY package.json package-lock.json ./
RUN if [ -n "$NPM_REGISTRY" ]; then npm config set registry "$NPM_REGISTRY"; fi \
    && npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
